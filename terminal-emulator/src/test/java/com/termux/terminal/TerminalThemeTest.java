package com.termux.terminal;

import org.junit.Assert;
import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;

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

    @Test
    public void validatesSafeThemeNames() {
        Assert.assertTrue(TerminalTheme.isValidThemeName("catppuccin-mocha"));
        Assert.assertTrue(TerminalTheme.isValidThemeName("  my_theme.v2  "));
        Assert.assertTrue(TerminalTheme.isValidThemeName("my-theme.properties"));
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

            Assert.assertNotNull(TerminalTheme.resolveThemeFile(themes, "good"));
            Assert.assertNotNull(TerminalTheme.resolveThemeFile(themes, "good.properties"));
            Assert.assertNotNull(TerminalTheme.resolveThemeFile(themes, "exact"));
            Assert.assertNotNull(TerminalTheme.loadThemeColors(themes, "exact"));
            Assert.assertNull(TerminalTheme.resolveThemeFile(themes, "../outside"));
            Assert.assertNull(TerminalTheme.resolveThemeFile(themes, "dir"));
            Assert.assertNull(TerminalTheme.resolveThemeFile(themes, "oversized"));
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
    public void parsesValidThemeAndRejectsInvalidContent() throws Exception {
        TempFiles files = new TempFiles();
        try {
            File themes = new File(files.dir, "themes");
            themes.mkdirs();
            files.write("themes/valid.properties",
                theme("#123456", "#abcdef", "#112233", "#445566")
                    + "selection=#778899\ncolor15=#fedcba\n");
            files.write("themes/unknown.properties", theme("#112233", "#000000", "#ffffff", "#ff0000")
                + "unknown=value\n");
            files.write("themes/badcolor.properties", "foreground=notacolor\n");
            files.write("themes/badindex.properties",
                "color256=#ffffff\n");

            int[] colors = TerminalTheme.loadThemeColors(themes, "valid");
            Assert.assertNotNull(colors);
            Assert.assertEquals(TextStyle.NUM_INDEXED_COLORS, colors.length);
            Assert.assertEquals(0xff123456, colors[TextStyle.COLOR_INDEX_FOREGROUND]);
            Assert.assertEquals(0xffabcdef, colors[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(0xff112233, colors[TextStyle.COLOR_INDEX_CURSOR]);
            Assert.assertEquals(0xff445566, colors[0]);
            Assert.assertEquals(0xfffedcba, colors[15]);
            Assert.assertNull(TerminalTheme.loadThemeColors(themes, "unknown"));
            Assert.assertNull(TerminalTheme.loadThemeColors(themes, "badcolor"));
            Assert.assertNull(TerminalTheme.loadThemeColors(themes, "badindex"));
        } finally {
            files.delete();
        }
    }

    @Test
    public void acceptsTermuxStylingExtendedPalette() throws Exception {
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
            Assert.assertTrue(Arrays.equals(TerminalColorScheme.defaultColors(), defaults));

            files.write("themes/too-high.properties", "color256=#ffffff\n");
            files.write("themes/too-low.properties", "color-1=#ffffff\n");
            Assert.assertNull(TerminalTheme.loadThemeColors(themes, "too-high"));
            Assert.assertNull(TerminalTheme.loadThemeColors(themes, "too-low"));
        } finally {
            files.delete();
        }
    }

    @Test
    public void validatesSelectionForCompatibilityAndIgnoresIt() throws Exception {
        TempFiles files = new TempFiles();
        try {
            File themes = new File(files.dir, "themes");
            themes.mkdirs();
            files.write("themes/selected.properties",
                "foreground=#111111\nbackground=#eeeeee\ncursor=#123456\nselection=#abcdef\n");
            files.write("themes/badselection.properties", "selection=notacolor\n");

            int[] colors = TerminalTheme.loadThemeColors(themes, "selected");
            Assert.assertNotNull(colors);
            Assert.assertEquals(0xff111111, colors[TextStyle.COLOR_INDEX_FOREGROUND]);
            Assert.assertEquals(0xffeeeeee, colors[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(0xff123456, colors[TextStyle.COLOR_INDEX_CURSOR]);
            Assert.assertNull(TerminalTheme.loadThemeColors(themes, "badselection"));
        } finally {
            files.delete();
        }
    }

    @Test
    public void selectsLightDarkWithSafeFallbacks() throws Exception {
        TempFiles files = new TempFiles();
        try {
            File themes = new File(files.dir, "themes");
            themes.mkdirs();
            files.write("themes/light.properties", theme("#111111", "#eeeeee", "#333333", "#444444"));
            files.write("themes/dark.properties", theme("#eeeeee", "#111111", "#cccccc", "#222222"));
            files.write("themes/invalid.properties", "foreground=broken\n");
            File legacy = files.write("colors.properties", theme("#aaaaaa", "#bbbbbb", "#cccccc", "#dddddd"));

            int[] dark = TerminalTheme.selectColors(themes, "light", "dark", true, legacy);
            Assert.assertEquals(0xff111111, dark[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(0xff222222, dark[0]);

            int[] light = TerminalTheme.selectColors(themes, "light", "dark", false, legacy);
            Assert.assertEquals(0xffeeeeee, light[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(0xff444444, light[0]);

            int[] fallback = TerminalTheme.selectColors(themes, "invalid", "missing", false, legacy);
            Assert.assertEquals(0xffbbbbbb, fallback[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(0xffdddddd, fallback[0]);

            int[] legacyFallback = TerminalTheme.selectColors(themes, "missing", "missing", true,
                new File(files.dir, "missing-colors.properties"));
            Assert.assertTrue(Arrays.equals(TerminalColorScheme.defaultColors(), legacyFallback));

            int[] unset = TerminalTheme.selectColors(themes, null, null, false, legacy);
            Assert.assertEquals(0xffbbbbbb, unset[TextStyle.COLOR_INDEX_BACKGROUND]);
        } finally {
            files.delete();
        }
    }

    private static String repeat(char c, int count) {
        char[] chars = new char[count];
        Arrays.fill(chars, c);
        return new String(chars);
    }

}
