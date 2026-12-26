package com.termux.terminal;

import org.junit.Assert;
import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class TerminalThemeTest {

    private static final class TempFiles {
        final File dir;

        TempFiles() throws IOException {
            dir = Files.createTempDirectory("termux-theme-test").toFile();
        }

        File write(String name, String content) throws IOException {
            File file = new File(dir, name);
            file.getParentFile().mkdirs();
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(content.getBytes(StandardCharsets.US_ASCII));
            }
            return file;
        }

        void delete() {
            deleteRecursively(dir);
        }

        private static void deleteRecursively(File file) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteRecursively(child);
            file.delete();
        }
    }

    private static String theme(String fg, String bg, String cursor, String color0) {
        return "foreground=" + fg + "\nbackground=" + bg + "\ncursor=" + cursor + "\ncolor0=" + color0 + "\n";
    }

    private static int[] builtinDark() {
        return TerminalColorScheme.builtinColors(true);
    }

    private static int[] builtinLight() {
        return TerminalColorScheme.builtinColors(false);
    }

    private static boolean containsWarning(TerminalTheme.Resolution resolution, String part) {
        for (String warning : resolution.warnings) {
            if (warning.contains(part)) return true;
        }
        return false;
    }

    @Test
    public void validatesSafeThemeNames() {
        Assert.assertTrue(TerminalTheme.isValidThemeName("catppuccin-mocha"));
        Assert.assertTrue(TerminalTheme.isValidThemeName("  my_theme.v2  "));
        Assert.assertTrue(TerminalTheme.isValidThemeName("my-theme.properties"));
        Assert.assertTrue(TerminalTheme.isBuiltinThemeName("builtin-light"));
        Assert.assertTrue(TerminalTheme.isBuiltinThemeName(" builtin-dark "));
        Assert.assertFalse(TerminalTheme.isBuiltinThemeName("builtin"));
        Assert.assertFalse(TerminalTheme.isValidThemeName(null));
        Assert.assertFalse(TerminalTheme.isValidThemeName(""));
        Assert.assertFalse(TerminalTheme.isValidThemeName("   "));
        Assert.assertFalse(TerminalTheme.isValidThemeName("."));
        Assert.assertFalse(TerminalTheme.isValidThemeName(".."));
        Assert.assertFalse(TerminalTheme.isValidThemeName("../colors"));
        Assert.assertFalse(TerminalTheme.isValidThemeName("sub/theme"));
        Assert.assertFalse(TerminalTheme.isValidThemeName("sub\\theme"));
        Assert.assertFalse(TerminalTheme.isValidThemeName("file:theme"));
        Assert.assertFalse(TerminalTheme.isValidThemeName("https://example.test/a"));
        Assert.assertFalse(TerminalTheme.isValidThemeName("bad\u0000name"));
        Assert.assertFalse(TerminalTheme.isValidThemeName("bad\nname"));
        Assert.assertFalse(TerminalTheme.isValidThemeName(".hidden"));
        Assert.assertFalse(TerminalTheme.isValidThemeName("bad..name"));
        Assert.assertFalse(TerminalTheme.isValidThemeName(".properties"));
        char[] longName = new char[TerminalTheme.MAX_THEME_NAME_LENGTH + 1];
        Arrays.fill(longName, 'a');
        Assert.assertFalse(TerminalTheme.isValidThemeName(new String(longName)));
        String maxStem = repeat('a',
            TerminalTheme.MAX_THEME_NAME_LENGTH - TerminalTheme.THEME_FILE_EXTENSION.length());
        Assert.assertTrue(TerminalTheme.isValidThemeName(maxStem));
        Assert.assertTrue(TerminalTheme.isValidThemeName(maxStem + TerminalTheme.THEME_FILE_EXTENSION));
        String overlongStem = repeat('a', maxStem.length() + 1);
        Assert.assertFalse(TerminalTheme.isValidThemeName(overlongStem));
        Assert.assertFalse(TerminalTheme.isValidThemeName(overlongStem + TerminalTheme.THEME_FILE_EXTENSION));
    }

    @Test
    public void resolvesOnlyRegularBoundedFilesInsideThemesDir() throws Exception {
        TempFiles files = new TempFiles();
        try {
            File themes = new File(files.dir, "themes");
            themes.mkdirs();
            files.write("themes/good.properties", theme("#ffffff", "#000000", "#111111", "#222222"));
            files.write("outside.properties", theme("#ffffff", "#000000", "#111111", "#222222"));
            File dirNamedTheme = new File(themes, "dir.properties");
            dirNamedTheme.mkdirs();
            files.write("themes/oversized.properties", repeat('x', TerminalTheme.MAX_THEME_FILE_BYTES + 1));
            String exactContent = theme("#ffffff", "#000000", "#111111", "#222222");
            StringBuilder exact = new StringBuilder(exactContent);
            while (exact.length() + 2 <= TerminalTheme.MAX_THEME_FILE_BYTES) exact.append("#\n");
            if (exact.length() < TerminalTheme.MAX_THEME_FILE_BYTES) exact.append('#');
            Assert.assertEquals(TerminalTheme.MAX_THEME_FILE_BYTES, exact.length());
            files.write("themes/exact.properties", exact.toString());
            File unreadable = files.write("themes/unreadable.properties",
                theme("#ffffff", "#000000", "#111111", "#222222"));
            Files.createSymbolicLink(new File(themes, "escape.properties").toPath(),
                new File(files.dir, "outside.properties").toPath());
            files.write("themes/builtin-dark.properties", theme("#ffffff", "#000000", "#111111", "#222222"));

            Assert.assertNotNull(TerminalTheme.resolveThemeFile(themes, "good"));
            Assert.assertNotNull(TerminalTheme.resolveThemeFile(themes, "good.properties"));
            Assert.assertNotNull(TerminalTheme.resolveThemeFile(themes, "exact"));
            Assert.assertNotNull(TerminalTheme.loadThemeColors(themes, "exact"));
            Assert.assertNull(TerminalTheme.resolveThemeFile(themes, "../outside"));
            Assert.assertNull(TerminalTheme.resolveThemeFile(themes, "dir"));
            Assert.assertNull(TerminalTheme.resolveThemeFile(themes, "oversized"));
            Assert.assertNull(TerminalTheme.resolveThemeFile(themes, "builtin-dark"));
            Assert.assertNull(TerminalTheme.resolveThemeFile(themes, "builtin-light"));
            try {
                Assert.assertTrue(unreadable.setReadable(false, false));
                Assert.assertNull(TerminalTheme.resolveThemeFile(themes, "unreadable"));
            } finally {
                unreadable.setReadable(true, false);
            }
            Assert.assertNull(TerminalTheme.resolveThemeFile(themes, "escape"));
            Assert.assertNull(TerminalTheme.resolveThemeFile(themes, "missing"));
            Assert.assertNull(TerminalTheme.resolveThemeFile(new File(files.dir, "missing-dir"), "good"));
        } finally {
            files.delete();
        }
    }

    @Test
    public void allowsSymlinkedThemesInsideAllowedRootOnly() throws Exception {
        TempFiles files = new TempFiles();
        try {
            File home = new File(files.dir, "home");
            File themes = new File(home, ".termux/themes");
            themes.mkdirs();
            files.write("home/dotfiles/termux/.termux/themes/mocha.properties",
                "mode=dark\n" + theme("#123456", "#1e1e2e", "#abcdef", "#45475a"));
            Files.createSymbolicLink(new File(themes, "mocha.properties").toPath(),
                new File(home, "dotfiles/termux/.termux/themes/mocha.properties").toPath());
            files.write("outside.properties",
                theme("#ffffff", "#000000", "#111111", "#222222"));
            Files.createSymbolicLink(new File(themes, "escape.properties").toPath(),
                new File(files.dir, "outside.properties").toPath());
            File directoryTarget = new File(home, "dir-theme");
            directoryTarget.mkdirs();
            Files.createSymbolicLink(new File(themes, "dir.properties").toPath(),
                directoryTarget.toPath());
            files.write("home/oversized.properties",
                repeat('x', TerminalTheme.MAX_THEME_FILE_BYTES + 1));
            Files.createSymbolicLink(new File(themes, "oversized.properties").toPath(),
                new File(home, "oversized.properties").toPath());
            File unreadable = files.write("home/unreadable.properties",
                theme("#ffffff", "#000000", "#111111", "#222222"));
            Files.createSymbolicLink(new File(themes, "unreadable.properties").toPath(),
                unreadable.toPath());
            File colors = files.write("home/colors.properties", "theme-dark=mocha\n");
            files.write("home/dotfiles/termux/.termux/colors.properties", "theme-dark=mocha\n");
            File symlinkedColors = new File(home, ".termux/colors.properties");
            Files.createSymbolicLink(symlinkedColors.toPath(),
                new File(home, "dotfiles/termux/.termux/colors.properties").toPath());
            File outsideColors = files.write("outside-colors.properties", "color0=#112233\n");
            File escapingColors = new File(home, ".termux/colors-escape.properties");
            Files.createSymbolicLink(escapingColors.toPath(), outsideColors.toPath());

            Assert.assertNull(TerminalTheme.resolveThemeFile(themes, "mocha"));
            Assert.assertNull(TerminalTheme.resolveThemeFile(themes, "mocha",
                new File(home, "missing-root")));
            Assert.assertNotNull(TerminalTheme.resolveThemeFile(themes, "mocha", home));
            int[] colorsLoaded = TerminalTheme.loadThemeColors(themes, "mocha", home);
            Assert.assertNotNull(colorsLoaded);
            Assert.assertEquals(0xff1e1e2e, colorsLoaded[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(0xff45475a, colorsLoaded[0]);
            TerminalTheme.Resolution resolution = TerminalTheme.resolve(themes, colors, true, home);
            Assert.assertEquals(0xff1e1e2e, resolution.colors[TextStyle.COLOR_INDEX_BACKGROUND]);
            TerminalTheme.Resolution symlinkColors = TerminalTheme.resolve(themes, symlinkedColors, true, home);
            Assert.assertEquals(0xff1e1e2e, symlinkColors.colors[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertNotNull(TerminalTheme.readColorsPropertiesMetadata(symlinkedColors, home));
            Assert.assertNull(TerminalTheme.readColorsPropertiesMetadata(escapingColors, home));
            Assert.assertNotNull(TerminalTheme.loadColorsFile(symlinkedColors, home));
            Assert.assertNull(TerminalTheme.loadColorsFile(escapingColors, home));
            TerminalTheme.Resolution escapedColors = TerminalTheme.resolve(themes, escapingColors, true, home);
            Assert.assertArrayEquals(builtinDark(), escapedColors.colors);

            List<String> legacyNames = names(TerminalTheme.listThemes(themes));
            Assert.assertFalse(legacyNames.contains("mocha"));
            List<String> allowedNames = names(TerminalTheme.listThemes(themes, home));
            Assert.assertTrue(allowedNames.contains("mocha"));
            Assert.assertFalse(allowedNames.contains("escape"));
            Assert.assertFalse(allowedNames.contains("dir"));
            Assert.assertFalse(allowedNames.contains("oversized"));
            Assert.assertTrue(names(TerminalTheme.listThemesForMode(themes, TerminalTheme.Mode.DARK, home))
                .contains("mocha"));

            Assert.assertNull(TerminalTheme.resolveThemeFile(themes, "escape", home));
            Assert.assertNull(TerminalTheme.resolveThemeFile(themes, "dir", home));
            Assert.assertNull(TerminalTheme.resolveThemeFile(themes, "oversized", home));
            Assert.assertNull(TerminalTheme.resolveThemeFile(themes, "../outside", home));
            try {
                Assert.assertTrue(unreadable.setReadable(false, false));
                Assert.assertNull(TerminalTheme.resolveThemeFile(themes, "unreadable", home));
            } finally {
                unreadable.setReadable(true, false);
            }
        } finally {
            files.delete();
        }
    }

    @Test
    public void rejectsThemesDirectorySymlinkOutsideAllowedRootAndAllowsInside() throws Exception {
        TempFiles files = new TempFiles();
        try {
            File home = new File(files.dir, "home");
            File termuxDir = new File(home, ".termux");
            Assert.assertTrue(termuxDir.mkdirs());
            File outsideThemes = new File(files.dir, "outside-themes");
            outsideThemes.mkdirs();
            files.write("outside-themes/mocha.properties",
                "mode=dark\n" + theme("#123456", "#1e1e2e", "#abcdef", "#45475a"));
            File themesLink = new File(termuxDir, "themes");
            Files.createSymbolicLink(themesLink.toPath(), outsideThemes.toPath());

            Assert.assertNull(TerminalTheme.resolveThemeFile(themesLink, "mocha", home));
            Assert.assertFalse(names(TerminalTheme.listThemes(themesLink, home)).contains("mocha"));

            File insideThemes = new File(home, "dotfiles/themes");
            files.write("home/dotfiles/themes/mocha.properties",
                "mode=dark\n" + theme("#123456", "#1e1e2e", "#abcdef", "#45475a"));
            Files.delete(themesLink.toPath());
            Files.createSymbolicLink(themesLink.toPath(), insideThemes.toPath());

            Assert.assertNotNull(TerminalTheme.resolveThemeFile(themesLink, "mocha", home));
            Assert.assertTrue(names(TerminalTheme.listThemes(themesLink, home)).contains("mocha"));
        } finally {
            files.delete();
        }
    }

    @Test
    public void parsesValidThemeAndRejectsInvalidContent() throws Exception {
        TempFiles files = new TempFiles();
        try {
            File themes = new File(files.dir, "themes");
            themes.mkdirs();
            files.write("themes/valid.properties",
                theme("#123456", "#abcdef", "#112233", "#445566")
                    + "selection=#778899\ncolor15=#fedcba\nmode=dark\n");
            files.write("themes/unknown.properties", theme("#112233", "#000000", "#ffffff", "#ff0000")
                + "unknown=value\n");
            files.write("themes/badcolor.properties", "foreground=notacolor\n");
            files.write("themes/badindex.properties", "color256=#ffffff\n");
            files.write("themes/badmode.properties", "mode=twilight\n");

            int[] colors = TerminalTheme.loadThemeColors(themes, "valid");
            Assert.assertNotNull(colors);
            Assert.assertEquals(TextStyle.NUM_INDEXED_COLORS, colors.length);
            Assert.assertEquals(0xff123456, colors[TextStyle.COLOR_INDEX_FOREGROUND]);
            Assert.assertEquals(0xffabcdef, colors[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(0xff112233, colors[TextStyle.COLOR_INDEX_CURSOR]);
            Assert.assertEquals(0xff778899, colors[TextStyle.COLOR_INDEX_SELECTION]);
            Assert.assertEquals(0xff445566, colors[0]);
            Assert.assertEquals(0xfffedcba, colors[15]);
            Assert.assertNull(TerminalTheme.loadThemeColors(themes, "unknown"));
            Assert.assertNull(TerminalTheme.loadThemeColors(themes, "badcolor"));
            Assert.assertNull(TerminalTheme.loadThemeColors(themes, "badindex"));
            Assert.assertNull(TerminalTheme.loadThemeColors(themes, "badmode"));
        } finally {
            files.delete();
        }
    }

    @Test
    public void acceptsTermuxStylingExtendedPaletteAndAllIndices() throws Exception {
        TempFiles files = new TempFiles();
        try {
            File themes = new File(files.dir, "themes");
            themes.mkdirs();
            files.write("themes/catppuccin-mocha.properties",
                "foreground=#cdd6f4\nbackground=#1e1e2e\ncursor=#f5e0dc\n"
                    + "color16=#fab387\ncolor17=#f5e0dc\n");
            files.write("themes/base16.properties",
                "color16=#e8bbd0\ncolor17=#cdab53\ncolor18=#3a3432\n"
                    + "color19=#4a4543\ncolor20=#807d7c\ncolor21=#d6d5d4\n");
            files.write("themes/max.properties", "color255=#eeeeee\n");

            StringBuilder all = new StringBuilder();
            for (int i = 0; i < 256; i++) {
                all.append("color").append(i).append("=#")
                    .append(String.format("%02x%02x%02x", i, 255 - i, (i * 7) & 0xff)).append('\n');
            }
            files.write("themes/all.properties", all.toString());

            int[] mocha = TerminalTheme.loadThemeColors(themes, "catppuccin-mocha");
            Assert.assertNotNull(mocha);
            Assert.assertEquals(0xfffab387, mocha[16]);
            Assert.assertEquals(0xfff5e0dc, mocha[17]);

            int[] base16 = TerminalTheme.loadThemeColors(themes, "base16");
            Assert.assertNotNull(base16);
            Assert.assertEquals(0xffe8bbd0, base16[16]);
            Assert.assertEquals(0xffcdab53, base16[17]);
            Assert.assertEquals(0xff3a3432, base16[18]);
            Assert.assertEquals(0xff4a4543, base16[19]);
            Assert.assertEquals(0xff807d7c, base16[20]);
            Assert.assertEquals(0xffd6d5d4, base16[21]);

            int[] max = TerminalTheme.loadThemeColors(themes, "max");
            Assert.assertNotNull(max);
            Assert.assertEquals(TextStyle.NUM_INDEXED_COLORS, max.length);
            Assert.assertEquals(0xffeeeeee, max[255]);

            int[] every = TerminalTheme.loadThemeColors(themes, "all");
            Assert.assertNotNull(every);
            for (int i = 0; i < 256; i++) {
                Assert.assertEquals(0xff000000 | (i << 16) | ((255 - i) << 8) | ((i * 7) & 0xff),
                    every[i]);
            }
        } finally {
            files.delete();
        }
    }

    @Test
    public void acceptsStylingSyntaxAndRejectsOutOfRangeIndices() throws Exception {
        TempFiles files = new TempFiles();
        try {
            File themes = new File(files.dir, "themes");
            themes.mkdirs();
            files.write("themes/gruvbox-dark.properties",
                "! Neutral colors\nbackground: #1d2021\nforeground: #ebdbb2\n"
                    + "color16: #282828\ncolor17: #928374\n");
            files.write("themes/nancy.properties",
                "foreground:     #fff\nbackground:     #010101\ncolor16:        #000000\n");
            files.write("themes/default.properties", "# Using default color theme.");

            int[] gruvbox = TerminalTheme.loadThemeColors(themes, "gruvbox-dark");
            Assert.assertNotNull(gruvbox);
            Assert.assertEquals(0xff1d2021, gruvbox[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(0xffebdbb2, gruvbox[TextStyle.COLOR_INDEX_FOREGROUND]);
            Assert.assertEquals(0xff282828, gruvbox[16]);
            Assert.assertEquals(0xff928374, gruvbox[17]);

            int[] nancy = TerminalTheme.loadThemeColors(themes, "nancy");
            Assert.assertNotNull(nancy);
            Assert.assertEquals(0xffffffff, nancy[TextStyle.COLOR_INDEX_FOREGROUND]);
            Assert.assertEquals(0xff010101, nancy[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(0xff000000, nancy[16]);

            int[] defaults = TerminalTheme.loadThemeColors(themes, "default");
            Assert.assertNotNull(defaults);
            Assert.assertArrayEquals(TerminalColorScheme.defaultColors(), defaults);

            files.write("themes/too-high.properties", "color256=#ffffff\n");
            files.write("themes/too-low.properties", "color-1=#ffffff\n");
            Assert.assertNull(TerminalTheme.loadThemeColors(themes, "too-high"));
            Assert.assertNull(TerminalTheme.loadThemeColors(themes, "too-low"));
        } finally {
            files.delete();
        }
    }

    @Test
    public void selectionColorExplicitAndDerived() throws Exception {
        TempFiles files = new TempFiles();
        try {
            File explicitFile = files.write("colors.properties",
                "foreground=#111111\nbackground=#eeeeee\ncursor=#123456\nselection=#abcdef\n");
            TerminalTheme.Resolution explicit = TerminalTheme.resolve(files.dir, explicitFile, false);
            Assert.assertEquals(0xffabcdef, explicit.colors[TextStyle.COLOR_INDEX_SELECTION]);
            Assert.assertEquals(0xff123456, explicit.colors[TextStyle.COLOR_INDEX_CURSOR]);

            File derivedFile = files.write("derived.properties",
                "foreground=#ff0000\nbackground=#ffffff\n");
            TerminalTheme.Resolution derived = TerminalTheme.resolve(files.dir, derivedFile, false);
            int expected = TerminalColorScheme.deriveSelectionColor(0xffff0000, 0xffffffff);
            Assert.assertEquals(expected, derived.colors[TextStyle.COLOR_INDEX_SELECTION]);
            Assert.assertEquals(0xffffb3b3, expected);
            Assert.assertEquals(0xff000000, derived.colors[TextStyle.COLOR_INDEX_CURSOR]);

            File badFile = files.write("bad-selection.properties",
                "foreground=#111111\nbackground=#eeeeee\nselection=notacolor\n");
            Assert.assertNull(TerminalTheme.loadColorsFile(badFile));
            TerminalTheme.Resolution bad = TerminalTheme.resolve(files.dir, badFile, true);
            Assert.assertArrayEquals(builtinDark(), bad.colors);
        } finally {
            files.delete();
        }
    }

    @Test
    public void explicitModeAndMismatchWarningsUseThemeOwnMode() throws Exception {
        TempFiles files = new TempFiles();
        try {
            File themes = new File(files.dir, "themes");
            themes.mkdirs();
            files.write("themes/declared-light.properties",
                "mode=light\nforeground=#101010\nbackground=#fafafa\n");
            files.write("themes/declared-dark.properties",
                "mode=dark\nforeground=#eeeeee\nbackground=#101010\n");

            File colors = files.write("colors.properties", "theme-light=declared-light\ntheme-dark=declared-dark\n");
            TerminalTheme.Resolution light = TerminalTheme.resolve(themes, colors, false);
            Assert.assertFalse(light.modeMismatch);
            Assert.assertFalse(light.hasWarnings());
            Assert.assertEquals(TerminalTheme.Mode.LIGHT, light.mode);
            Assert.assertEquals(0xfffafafa, light.colors[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(builtinLight()[1], light.colors[1]);

            TerminalTheme.Resolution dark = TerminalTheme.resolve(themes, colors, true);
            Assert.assertFalse(dark.modeMismatch);
            Assert.assertFalse(dark.hasWarnings());
            Assert.assertEquals(TerminalTheme.Mode.DARK, dark.mode);
            Assert.assertEquals(0xff101010, dark.colors[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(builtinDark()[1], dark.colors[1]);

            files.write("colors.properties",
                "theme-dark=declared-light\ntheme-light=declared-dark\n");
            TerminalTheme.Resolution mismatch = TerminalTheme.resolve(themes, colors, true);
            Assert.assertTrue(mismatch.modeMismatch);
            Assert.assertTrue(mismatch.hasWarnings());
            Assert.assertTrue(containsWarning(mismatch, "light"));
            Assert.assertEquals(TerminalTheme.Mode.LIGHT, mismatch.mode);
            Assert.assertEquals(0xfffafafa, mismatch.colors[TextStyle.COLOR_INDEX_BACKGROUND]);
            // Missing keys use the file's declared light base, not the dark slot base.
            Assert.assertEquals(builtinLight()[1], mismatch.colors[1]);

            File builtinColors = files.write("builtin-colors.properties",
                "theme-dark=builtin-light\ntheme-light=builtin-dark\n");
            TerminalTheme.Resolution builtinMismatch = TerminalTheme.resolve(themes, builtinColors, true);
            Assert.assertTrue(builtinMismatch.modeMismatch);
            Assert.assertTrue(builtinMismatch.hasWarnings());
            Assert.assertEquals(TerminalTheme.Mode.LIGHT, builtinMismatch.mode);
            Assert.assertArrayEquals(builtinLight(), builtinMismatch.colors);

            TerminalTheme.Resolution builtinLightSlot = TerminalTheme.resolve(themes, builtinColors, false);
            Assert.assertTrue(builtinLightSlot.modeMismatch);
            Assert.assertEquals(TerminalTheme.Mode.DARK, builtinLightSlot.mode);
            Assert.assertArrayEquals(builtinDark(), builtinLightSlot.colors);
        } finally {
            files.delete();
        }
    }

    @Test
    public void invalidModeRejectsFile() throws Exception {
        TempFiles files = new TempFiles();
        try {
            File themes = new File(files.dir, "themes");
            themes.mkdirs();
            files.write("themes/bad-mode.properties",
                "mode=lightish\nforeground=#111111\nbackground=#eeeeee\n");
            File colors = files.write("colors.properties", "theme-dark=bad-mode\n");
            TerminalTheme.Resolution resolution = TerminalTheme.resolve(themes, colors, true);
            Assert.assertArrayEquals(builtinDark(), resolution.colors);
            Assert.assertFalse(resolution.modeMismatch);
            Assert.assertFalse(resolution.hasWarnings());
        } finally {
            files.delete();
        }
    }

    @Test
    public void unmarkedLegacyThemeInfersSlotModeAndKeepsSameModeBase() throws Exception {
        TempFiles files = new TempFiles();
        try {
            File themes = new File(files.dir, "themes");
            themes.mkdirs();
            files.write("themes/legacy.properties", "color1=#123456\n");
            File colors = files.write("colors.properties", "theme-light=legacy\ntheme-dark=legacy\n");

            TerminalTheme.Resolution light = TerminalTheme.resolve(themes, colors, false);
            Assert.assertFalse(light.modeMismatch);
            Assert.assertEquals(TerminalTheme.Mode.LIGHT, light.mode);
            Assert.assertEquals(0xff123456, light.colors[1]);
            Assert.assertEquals(0xffffffff, light.colors[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(0xff1f1f1f, light.colors[TextStyle.COLOR_INDEX_FOREGROUND]);

            TerminalTheme.Resolution dark = TerminalTheme.resolve(themes, colors, true);
            Assert.assertFalse(dark.modeMismatch);
            Assert.assertEquals(TerminalTheme.Mode.DARK, dark.mode);
            Assert.assertEquals(0xff123456, dark.colors[1]);
            Assert.assertEquals(0xff000000, dark.colors[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(0xffffffff, dark.colors[TextStyle.COLOR_INDEX_FOREGROUND]);
        } finally {
            files.delete();
        }
    }

    @Test
    public void missingThemeKeysFillFromDeclaredModeBuiltinNeverOppositeMode() throws Exception {
        TempFiles files = new TempFiles();
        try {
            File themes = new File(files.dir, "themes");
            themes.mkdirs();
            files.write("themes/partial-light.properties", "mode=light\ncolor0=#010203\n");
            files.write("themes/partial-dark.properties", "mode=dark\ncolor0=#040506\n");
            File colors = files.write("colors.properties", "theme-light=partial-light\ntheme-dark=partial-dark\n");

            TerminalTheme.Resolution light = TerminalTheme.resolve(themes, colors, false);
            Assert.assertEquals(TerminalTheme.Mode.LIGHT, light.mode);
            Assert.assertEquals(0xff010203, light.colors[0]);
            Assert.assertEquals(0xffffffff, light.colors[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(0xff1f1f1f, light.colors[TextStyle.COLOR_INDEX_FOREGROUND]);
            Assert.assertEquals(builtinLight()[1], light.colors[1]);
            Assert.assertNotEquals(builtinDark()[1], light.colors[1]);

            TerminalTheme.Resolution dark = TerminalTheme.resolve(themes, colors, true);
            Assert.assertEquals(TerminalTheme.Mode.DARK, dark.mode);
            Assert.assertEquals(0xff040506, dark.colors[0]);
            Assert.assertEquals(0xff000000, dark.colors[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(0xffffffff, dark.colors[TextStyle.COLOR_INDEX_FOREGROUND]);
            Assert.assertEquals(builtinDark()[16], dark.colors[16]);
        } finally {
            files.delete();
        }
    }

    @Test
    public void themeKeysWinOverLooseEntriesButFallBackWhenThemeMissingOrInvalid() throws Exception {
        TempFiles files = new TempFiles();
        try {
            File themes = new File(files.dir, "themes");
            themes.mkdirs();
            files.write("themes/active-dark.properties",
                "mode=dark\nforeground=#dddddd\nbackground=#222222\ncolor1=#0000ff\n");
            files.write("themes/broken.properties", "foreground=broken\n");

            File colors = files.write("colors.properties",
                "theme-light=missing\ntheme-dark=active-dark\n"
                    + "background=#111111\nforeground=#eeeeee\ncolor0=#ff0000\n"
                    + "selection=#00ff00\n");
            TerminalTheme.Resolution active = TerminalTheme.resolve(themes, colors, true);
            Assert.assertTrue(active.themeKeysWithLooseColors);
            Assert.assertTrue(active.hasWarnings());
            Assert.assertTrue(containsWarning(active, "loose"));
            Assert.assertEquals(0xff222222, active.colors[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(0xffdddddd, active.colors[TextStyle.COLOR_INDEX_FOREGROUND]);
            Assert.assertEquals(0xff0000ff, active.colors[1]);
            // Loose color0 and selection are ignored while the selected theme resolves.
            Assert.assertEquals(builtinDark()[0], active.colors[0]);
            Assert.assertEquals(
                TerminalColorScheme.deriveSelectionColor(0xffdddddd, 0xff222222),
                active.colors[TextStyle.COLOR_INDEX_SELECTION]);

            // Invalid selected theme falls back to loose entries, then builtin.
            File invalidFallback = files.write("invalid-fallback.properties",
                "theme-dark=broken\nbackground=#101010\ncolor0=#abcdef\n");
            TerminalTheme.Resolution fallback = TerminalTheme.resolve(themes, invalidFallback, true);
            Assert.assertTrue(fallback.themeKeysWithLooseColors);
            Assert.assertTrue(fallback.hasWarnings());
            Assert.assertEquals(0xff101010, fallback.colors[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(0xffabcdef, fallback.colors[0]);
            Assert.assertEquals(TerminalTheme.Mode.DARK, fallback.mode);

            File missingFallback = files.write("missing-fallback.properties",
                "theme-light=missing\nbackground=#ffffff\ncolor0=#abcdef\n");
            TerminalTheme.Resolution missing = TerminalTheme.resolve(themes, missingFallback, true);
            Assert.assertTrue(missing.themeKeysWithLooseColors);
            Assert.assertEquals(0xffffffff, missing.colors[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(0xff1f1f1f, missing.colors[TextStyle.COLOR_INDEX_FOREGROUND]);
            Assert.assertEquals(TerminalTheme.Mode.LIGHT, missing.mode);

            File noLoose = files.write("no-loose.properties", "theme-dark=broken\n");
            TerminalTheme.Resolution builtin = TerminalTheme.resolve(themes, noLoose, true);
            Assert.assertArrayEquals(builtinDark(), builtin.colors);
            Assert.assertFalse(builtin.themeKeysWithLooseColors);
        } finally {
            files.delete();
        }
    }

    @Test
    public void concreteColorsMissingKeysUseDeclaredModeBackgroundLuminanceThenTerminalMode()
        throws Exception {
        TempFiles files = new TempFiles();
        try {
            File declared = files.write("declared.properties", "mode=light\ncolor0=#010101\n");
            TerminalTheme.Resolution declaredLight = TerminalTheme.resolve(files.dir, declared, true);
            Assert.assertEquals(TerminalTheme.Mode.LIGHT, declaredLight.mode);
            Assert.assertEquals(0xff010101, declaredLight.colors[0]);
            Assert.assertEquals(0xffffffff, declaredLight.colors[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(0xff1f1f1f, declaredLight.colors[TextStyle.COLOR_INDEX_FOREGROUND]);
            Assert.assertEquals(builtinLight()[1], declaredLight.colors[1]);

            File declaredDarkOverridesLuminance = files.write("declared-dark.properties",
                "mode=dark\nbackground=#ffffff\ncolor0=#010101\n");
            TerminalTheme.Resolution darkOverride = TerminalTheme.resolve(files.dir,
                declaredDarkOverridesLuminance, false);
            Assert.assertEquals(TerminalTheme.Mode.DARK, darkOverride.mode);
            Assert.assertEquals(builtinDark()[TextStyle.COLOR_INDEX_FOREGROUND],
                darkOverride.colors[TextStyle.COLOR_INDEX_FOREGROUND]);
            Assert.assertEquals(builtinDark()[1], darkOverride.colors[1]);

            File bright = files.write("bright.properties", "background=#ffffff\ncolor0=#020202\n");
            TerminalTheme.Resolution brightResolution = TerminalTheme.resolve(files.dir, bright, true);
            Assert.assertEquals(TerminalTheme.Mode.LIGHT, brightResolution.mode);
            Assert.assertEquals(0xff1f1f1f, brightResolution.colors[TextStyle.COLOR_INDEX_FOREGROUND]);
            Assert.assertEquals(builtinLight()[2], brightResolution.colors[2]);

            File darkBg = files.write("dark-bg.properties", "background=#000000\ncolor0=#020202\n");
            TerminalTheme.Resolution darkResolution = TerminalTheme.resolve(files.dir, darkBg, false);
            Assert.assertEquals(TerminalTheme.Mode.DARK, darkResolution.mode);
            Assert.assertEquals(0xffffffff, darkResolution.colors[TextStyle.COLOR_INDEX_FOREGROUND]);
            Assert.assertEquals(builtinDark()[2], darkResolution.colors[2]);

            File terminalOnly = files.write("terminal-only.properties", "color0=#030303\n");
            TerminalTheme.Resolution terminalLight = TerminalTheme.resolve(files.dir, terminalOnly, false);
            Assert.assertEquals(TerminalTheme.Mode.LIGHT, terminalLight.mode);
            Assert.assertEquals(0xffffffff, terminalLight.colors[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(builtinLight()[3], terminalLight.colors[3]);
            TerminalTheme.Resolution terminalDark = TerminalTheme.resolve(files.dir, terminalOnly, true);
            Assert.assertEquals(TerminalTheme.Mode.DARK, terminalDark.mode);
            Assert.assertEquals(0xff000000, terminalDark.colors[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(builtinDark()[3], terminalDark.colors[3]);
        } finally {
            files.delete();
        }
    }

    @Test
    public void commentOnlyEmptyAndMissingColorsPropertiesResetToBuiltinTerminalMode()
        throws Exception {
        TempFiles files = new TempFiles();
        try {
            File commentOnly = files.write("comment.properties", "# Using default color theme.\n");
            File empty = files.write("empty.properties", "");
            File invalid = files.write("invalid.properties", "foreground=broken\n");
            File missing = new File(files.dir, "missing.properties");

            for (File file : new File[]{commentOnly, empty, invalid, missing}) {
                TerminalTheme.Resolution light = TerminalTheme.resolve(files.dir, file, false);
                Assert.assertArrayEquals(builtinLight(), light.colors);
                Assert.assertFalse(light.hasWarnings());
                TerminalTheme.Resolution dark = TerminalTheme.resolve(files.dir, file, true);
                Assert.assertArrayEquals(builtinDark(), dark.colors);
                Assert.assertFalse(dark.hasWarnings());
            }
        } finally {
            files.delete();
        }
    }

    @Test
    public void builtinThemesAreReservedAndHaveExpectedPalettes() throws Exception {
        TempFiles files = new TempFiles();
        try {
            int[] dark = builtinDark();
            Assert.assertArrayEquals(TerminalColorScheme.defaultColors(), dark);
            Assert.assertEquals(0xff000000, dark[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(0xffffffff, dark[TextStyle.COLOR_INDEX_FOREGROUND]);
            Assert.assertEquals(0xffffffff, dark[TextStyle.COLOR_INDEX_CURSOR]);
            Assert.assertEquals(0xff000000, dark[0]);
            Assert.assertEquals(0xffcd0000, dark[1]);
            Assert.assertEquals(0xffffffff, dark[15]);
            Assert.assertEquals(0xff000000, dark[16]);
            Assert.assertEquals(0xffeeeeee, dark[255]);
            Assert.assertEquals(0xff4d4d4d, dark[TextStyle.COLOR_INDEX_SELECTION]);

            int[] light = builtinLight();
            Assert.assertEquals(0xffffffff, light[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(0xff1f1f1f, light[TextStyle.COLOR_INDEX_FOREGROUND]);
            Assert.assertEquals(0xff000000, light[TextStyle.COLOR_INDEX_CURSOR]);
            Assert.assertEquals(0xff202020, light[0]);
            Assert.assertEquals(builtinLight()[TextStyle.COLOR_INDEX_SELECTION],
                light[TextStyle.COLOR_INDEX_SELECTION]);
            Assert.assertEquals(TerminalColorScheme.deriveSelectionColor(0xff1f1f1f, 0xffffffff),
                light[TextStyle.COLOR_INDEX_SELECTION]);
            Assert.assertArrayEquals(
                Arrays.copyOfRange(dark, 16, 256),
                Arrays.copyOfRange(light, 16, 256));
            for (int i = 0; i < 16; i++) {
                Assert.assertTrue("ANSI " + i + " contrast against light background",
                    TerminalColors.getContrastRatio(light[i], light[TextStyle.COLOR_INDEX_BACKGROUND])
                        >= 4.5);
            }

            File themes = new File(files.dir, "themes");
            themes.mkdirs();
            files.write("themes/builtin-dark.properties", "background=#123456\n");
            File builtinFile = files.write("builtin.properties",
                "theme-light=builtin-light\ntheme-dark=builtin-dark\n");
            Assert.assertArrayEquals(builtinLight(), TerminalTheme.resolve(themes, builtinFile, false).colors);
            Assert.assertArrayEquals(builtinDark(), TerminalTheme.resolve(themes, builtinFile, true).colors);

            List<String> listed = new ArrayList<>();
            for (TerminalTheme.ThemeInfo info : TerminalTheme.listThemes(themes)) {
                listed.add(info.name);
            }
            Assert.assertEquals(Arrays.asList("builtin-dark", "builtin-light"), listed);
        } finally {
            files.delete();
        }
    }

    @Test
    public void listsThemesWithDeclaredModesAndFiltersByMode() throws Exception {
        TempFiles files = new TempFiles();
        try {
            File themes = new File(files.dir, "themes");
            themes.mkdirs();
            files.write("themes/light-decl.properties", "mode=light\nforeground=#111111\n");
            files.write("themes/dark-decl.properties", "mode=dark\nforeground=#eeeeee\n");
            files.write("themes/legacy.properties", "foreground=#abcdef\n");
            files.write("themes/comment.properties", "# Default\n");
            files.write("themes/bad.properties", "foreground=broken\n");
            files.write("themes/bad name.properties", "foreground=#123456\n");
            files.write("themes/oversized.properties", repeat('x', TerminalTheme.MAX_THEME_FILE_BYTES + 1));
            files.write("themes/not-theme.txt", "foreground=#123456\n");
            new File(themes, "dir.properties").mkdirs();
            files.write("outside.properties", "foreground=#123456\n");
            Files.createSymbolicLink(new File(themes, "escape.properties").toPath(),
                new File(files.dir, "outside.properties").toPath());

            List<String> all = new ArrayList<>();
            List<TerminalTheme.ThemeInfo> infoList = TerminalTheme.listThemes(themes);
            for (TerminalTheme.ThemeInfo info : infoList) all.add(info.name);
            Assert.assertEquals(Arrays.asList(
                "builtin-dark", "builtin-light", "comment", "dark-decl", "legacy", "light-decl"),
                all);

            for (TerminalTheme.ThemeInfo info : infoList) {
                if ("light-decl".equals(info.name)) {
                    Assert.assertEquals(TerminalTheme.Mode.LIGHT, info.declaredMode);
                    Assert.assertFalse(info.builtin);
                } else if ("dark-decl".equals(info.name)) {
                    Assert.assertEquals(TerminalTheme.Mode.DARK, info.declaredMode);
                    Assert.assertFalse(info.builtin);
                } else if ("legacy".equals(info.name) || "comment".equals(info.name)) {
                    Assert.assertNull(info.declaredMode);
                    Assert.assertFalse(info.builtin);
                } else if ("builtin-dark".equals(info.name)) {
                    Assert.assertEquals(TerminalTheme.Mode.DARK, info.declaredMode);
                    Assert.assertTrue(info.builtin);
                } else if ("builtin-light".equals(info.name)) {
                    Assert.assertEquals(TerminalTheme.Mode.LIGHT, info.declaredMode);
                    Assert.assertTrue(info.builtin);
                }
            }

            List<String> lightNames = names(TerminalTheme.listThemesForMode(themes, TerminalTheme.Mode.LIGHT));
            Assert.assertEquals(Arrays.asList("builtin-light", "comment", "legacy", "light-decl"),
                lightNames);
            List<String> darkNames = names(TerminalTheme.listThemesForMode(themes, TerminalTheme.Mode.DARK));
            Assert.assertEquals(Arrays.asList("builtin-dark", "comment", "dark-decl", "legacy"),
                darkNames);
            Assert.assertTrue(TerminalTheme.listThemesForMode(themes, null).isEmpty());
        } finally {
            files.delete();
        }
    }

    @Test
    public void readsColorsPropertiesMetadata() throws Exception {
        TempFiles files = new TempFiles();
        try {
            File mixed = files.write("mixed.properties",
                "theme-light=latte\ntheme-dark=mocha\nmode=dark\nforeground=#111111\n");
            TerminalTheme.ColorsPropertiesMetadata mixedMetadata =
                TerminalTheme.readColorsPropertiesMetadata(mixed);
            Assert.assertNotNull(mixedMetadata);
            Assert.assertEquals("latte", mixedMetadata.themeLight);
            Assert.assertEquals("mocha", mixedMetadata.themeDark);
            Assert.assertEquals(TerminalTheme.Mode.DARK, mixedMetadata.declaredMode);
            Assert.assertTrue(mixedMetadata.hasLooseColors);
            Assert.assertTrue(mixedMetadata.hasThemeKeys);
            Assert.assertTrue(mixedMetadata.themeKeysWithLooseColors);

            File themeOnly = files.write("theme-only.properties",
                "theme-light=latte\ntheme-dark=mocha\n");
            TerminalTheme.ColorsPropertiesMetadata themeOnlyMetadata =
                TerminalTheme.readColorsPropertiesMetadata(themeOnly);
            Assert.assertNotNull(themeOnlyMetadata);
            Assert.assertFalse(themeOnlyMetadata.hasLooseColors);
            Assert.assertTrue(themeOnlyMetadata.hasThemeKeys);
            Assert.assertFalse(themeOnlyMetadata.themeKeysWithLooseColors);
            Assert.assertNull(themeOnlyMetadata.declaredMode);

            File concreteOnly = files.write("concrete-only.properties",
                "mode=light\nbackground=#ffffff\ncolor0=#000000\n");
            TerminalTheme.ColorsPropertiesMetadata concreteMetadata =
                TerminalTheme.readColorsPropertiesMetadata(concreteOnly);
            Assert.assertNotNull(concreteMetadata);
            Assert.assertNull(concreteMetadata.themeLight);
            Assert.assertNull(concreteMetadata.themeDark);
            Assert.assertEquals(TerminalTheme.Mode.LIGHT, concreteMetadata.declaredMode);
            Assert.assertTrue(concreteMetadata.hasLooseColors);
            Assert.assertFalse(concreteMetadata.hasThemeKeys);
            Assert.assertFalse(concreteMetadata.themeKeysWithLooseColors);

            Assert.assertNull(TerminalTheme.readColorsPropertiesMetadata(
                new File(files.dir, "missing.properties")));
            File invalid = files.write("invalid.properties", "foreground=broken\n");
            Assert.assertNull(TerminalTheme.readColorsPropertiesMetadata(invalid));
        } finally {
            files.delete();
        }
    }

    private static List<String> names(List<TerminalTheme.ThemeInfo> themes) {
        List<String> names = new ArrayList<>();
        for (TerminalTheme.ThemeInfo info : themes) names.add(info.name);
        return names;
    }

    private static String repeat(char c, int count) {
        char[] chars = new char[count];
        Arrays.fill(chars, c);
        return new String(chars);
    }

}
