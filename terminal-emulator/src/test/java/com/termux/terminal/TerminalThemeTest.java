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
                "color16=#ffffff\n");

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

    @Test
    public void javaBackendAppliesLivePaletteWithoutReset() {
        final int[] notifications = {0};
        TerminalOutput output = new TerminalOutput() {
            @Override public void write(byte[] data, int offset, int count) { }
            @Override public void titleChanged(String oldTitle, String newTitle) { }
            @Override public void onCopyTextToClipboard(String text) { }
            @Override public void onPasteTextFromClipboard() { }
            @Override public void onBell() { }
            @Override public void onColorsChanged() { notifications[0]++; }
        };
        JavaSessionBackend backend = new JavaSessionBackend(output, 10, 4, 8, 16, 10, null);
        try {
            int[] colors = TerminalColorScheme.defaultColors();
            colors[0] = 0xff010203;
            colors[TextStyle.COLOR_INDEX_FOREGROUND] = 0xff040506;
            colors[TextStyle.COLOR_INDEX_BACKGROUND] = 0xff070809;
            colors[TextStyle.COLOR_INDEX_CURSOR] = 0xff0a0b0c;
            int before = notifications[0];
            backend.setColors(colors);
            int[] live = backend.getEmulator().getColors().mCurrentColors;
            Assert.assertEquals(0xff010203, live[0]);
            Assert.assertEquals(0xff040506, live[TextStyle.COLOR_INDEX_FOREGROUND]);
            Assert.assertEquals(0xff070809, live[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(0xff0a0b0c, live[TextStyle.COLOR_INDEX_CURSOR]);
            Assert.assertEquals(before + 1, notifications[0]);
        } finally {
            backend.close();
        }
    }

    private static String repeat(char c, int count) {
        char[] chars = new char[count];
        Arrays.fill(chars, c);
        return new String(chars);
    }

}
