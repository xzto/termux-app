package com.termux.app.fragments.settings.termux;

import com.termux.terminal.TerminalTheme;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class TerminalThemeStoreTest {

    private static File tempDir() throws Exception {
        return Files.createTempDirectory("termux-theme-store-test").toFile();
    }

    private static File write(File file, String content) throws Exception {
        file.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(content.getBytes(StandardCharsets.US_ASCII));
        }
        return file;
    }

    private static List<String> names(List<TerminalTheme.ThemeInfo> themes) {
        List<String> names = new ArrayList<>();
        for (TerminalTheme.ThemeInfo theme : themes) names.add(theme.name);
        return names;
    }

    @Test
    public void listsFilteredThemesLegacyInBothAndBuiltins() throws Exception {
        File dir = tempDir();
        File themes = new File(dir, "themes");
        write(new File(themes, "latte.properties"), "mode=light\nbackground=#ffffff\n");
        write(new File(themes, "mocha.properties"), "mode=dark\nbackground=#000000\n");
        write(new File(themes, "legacy.properties"), "background=#123456\n");
        write(new File(themes, "invalid.properties"), "mode=sideways\nbackground=#123456\n");
        File colors = new File(dir, "colors.properties");
        TerminalThemeStore store = new TerminalThemeStore(themes, colors);

        List<String> light = names(store.listForMode(TerminalTheme.Mode.LIGHT));
        Assert.assertTrue(light.contains(TerminalTheme.BUILTIN_LIGHT));
        Assert.assertFalse(light.contains(TerminalTheme.BUILTIN_DARK));
        Assert.assertTrue(light.contains("latte"));
        Assert.assertTrue(light.contains("legacy"));
        Assert.assertFalse(light.contains("mocha"));
        Assert.assertFalse(light.contains("invalid"));

        List<String> dark = names(store.listForMode(TerminalTheme.Mode.DARK));
        Assert.assertTrue(dark.contains(TerminalTheme.BUILTIN_DARK));
        Assert.assertFalse(dark.contains(TerminalTheme.BUILTIN_LIGHT));
        Assert.assertTrue(dark.contains("mocha"));
        Assert.assertTrue(dark.contains("legacy"));
        Assert.assertFalse(dark.contains("latte"));
        Assert.assertFalse(dark.contains("invalid"));
    }

    @Test
    public void updatesAndRemovesThemeKeysInPlacePreservingConcreteEntries() throws Exception {
        File dir = tempDir();
        File themes = new File(dir, "themes");
        File colors = write(new File(dir, "colors.properties"),
            "# keep this comment\nforeground=#112233\nbackground=#445566\ncolor0=#778899\ntheme-dark=old\n");
        TerminalThemeStore store = new TerminalThemeStore(themes, colors);

        Assert.assertTrue(store.selectTheme(TerminalTheme.PROPERTY_THEME_LIGHT, "latte"));
        Assert.assertTrue(store.selectTheme(TerminalTheme.PROPERTY_THEME_DARK, "mocha"));
        String content = new String(Files.readAllBytes(colors.toPath()), StandardCharsets.UTF_8);
        Assert.assertTrue(content.contains("# keep this comment"));
        Assert.assertTrue(content.contains("foreground=#112233"));
        Assert.assertTrue(content.contains("background=#445566"));
        Assert.assertTrue(content.contains("color0=#778899"));
        Assert.assertTrue(content.contains("theme-light=latte"));
        Assert.assertTrue(content.contains("theme-dark=mocha"));
        Assert.assertFalse(content.contains("theme-dark=old"));

        TerminalTheme.ColorsPropertiesMetadata metadata = store.readMetadata();
        Assert.assertNotNull(metadata);
        Assert.assertEquals("latte", metadata.themeLight);
        Assert.assertEquals("mocha", metadata.themeDark);
        Assert.assertTrue(metadata.hasLooseColors);
        Assert.assertTrue(metadata.themeKeysWithLooseColors);

        Assert.assertTrue(store.selectTheme(TerminalTheme.PROPERTY_THEME_LIGHT, ""));
        content = new String(Files.readAllBytes(colors.toPath()), StandardCharsets.UTF_8);
        Assert.assertFalse(content.contains("theme-light="));
        Assert.assertTrue(content.contains("theme-dark=mocha"));
        Assert.assertTrue(content.contains("color0=#778899"));
        metadata = store.readMetadata();
        Assert.assertNull(metadata.themeLight);
        Assert.assertEquals("mocha", metadata.themeDark);

        Assert.assertTrue(store.selectTheme(TerminalTheme.PROPERTY_THEME_DARK, null));
        content = new String(Files.readAllBytes(colors.toPath()), StandardCharsets.UTF_8);
        Assert.assertFalse(content.contains("theme-dark="));
        Assert.assertTrue(content.contains("foreground=#112233"));
        metadata = store.readMetadata();
        Assert.assertFalse(metadata.hasThemeKeys);
        Assert.assertFalse(metadata.themeKeysWithLooseColors);
    }

    @Test
    public void rejectsInvalidThemeNamesWithoutChangingFile() throws Exception {
        File dir = tempDir();
        File colors = write(new File(dir, "colors.properties"), "color0=#112233\n");
        TerminalThemeStore store = new TerminalThemeStore(new File(dir, "themes"), colors);

        Assert.assertFalse(store.selectTheme(TerminalTheme.PROPERTY_THEME_DARK, "../escape"));
        Assert.assertFalse(store.selectTheme(TerminalTheme.PROPERTY_THEME_DARK, "file:mocha"));
        Assert.assertFalse(store.selectTheme("other-key", "mocha"));
        String content = new String(Files.readAllBytes(colors.toPath()), StandardCharsets.UTF_8);
        Assert.assertEquals("color0=#112233\n", content);

        Assert.assertTrue(store.selectTheme(TerminalTheme.PROPERTY_THEME_DARK, TerminalTheme.BUILTIN_DARK));
        Assert.assertTrue(store.selectTheme(TerminalTheme.PROPERTY_THEME_LIGHT, "latte.properties"));
    }

    @Test
    public void listsSymlinkedThemesOnlyWithAllowedRoot() throws Exception {
        File dir = tempDir();
        File home = new File(dir, "home");
        File themes = new File(home, ".termux/themes");
        File colors = new File(home, ".termux/colors.properties");
        write(new File(home, "dotfiles/termux/.termux/themes/mocha.properties"),
            "mode=dark\nbackground=#000000\n");
        themes.mkdirs();
        Files.createSymbolicLink(new File(themes, "mocha.properties").toPath(),
            new File(home, "dotfiles/termux/.termux/themes/mocha.properties").toPath());

        TerminalThemeStore strict = new TerminalThemeStore(themes, colors);
        Assert.assertFalse(names(strict.listForMode(TerminalTheme.Mode.DARK)).contains("mocha"));

        TerminalThemeStore store = new TerminalThemeStore(themes, colors, home);
        Assert.assertTrue(names(store.listForMode(TerminalTheme.Mode.DARK)).contains("mocha"));
    }

    @Test
    public void selectThemeWritesThroughSymlinkedColorsInsideRootAndRejectsEscaping()
        throws Exception {
        File dir = tempDir();
        File home = new File(dir, "home");
        File termuxDir = new File(home, ".termux");
        File themes = new File(termuxDir, "themes");
        File target = write(new File(home, "dotfiles/colors.properties"),
            "# keep\ncolor0=#112233\n");
        Assert.assertTrue(termuxDir.mkdirs());
        File colorsLink = new File(termuxDir, "colors.properties");
        Files.createSymbolicLink(colorsLink.toPath(), target.toPath());
        TerminalThemeStore store = new TerminalThemeStore(themes, colorsLink, home);

        Assert.assertTrue(store.selectTheme(TerminalTheme.PROPERTY_THEME_DARK, "mocha"));
        Assert.assertTrue(Files.isSymbolicLink(colorsLink.toPath()));
        String content = new String(Files.readAllBytes(target.toPath()), StandardCharsets.UTF_8);
        Assert.assertTrue(content.contains("# keep"));
        Assert.assertTrue(content.contains("color0=#112233"));
        Assert.assertTrue(content.contains("theme-dark=mocha"));

        File outside = write(new File(dir, "outside.properties"), "color0=#445566\n");
        File escaping = new File(termuxDir, "escaping.properties");
        Files.createSymbolicLink(escaping.toPath(), outside.toPath());
        TerminalThemeStore escapingStore = new TerminalThemeStore(themes, escaping, home);
        Assert.assertFalse(escapingStore.selectTheme(TerminalTheme.PROPERTY_THEME_DARK, "mocha"));
        Assert.assertTrue(Files.isSymbolicLink(escaping.toPath()));
        Assert.assertEquals("color0=#445566\n",
            new String(Files.readAllBytes(outside.toPath()), StandardCharsets.UTF_8));
    }

    @Test
    public void selectThemeCreatesMissingColorsPropertiesInsideAllowedRoot() throws Exception {
        File dir = tempDir();
        File home = new File(dir, "home");
        File termuxDir = new File(home, ".termux");
        Assert.assertTrue(termuxDir.mkdirs());
        File colors = new File(termuxDir, "colors.properties");
        TerminalThemeStore store = new TerminalThemeStore(new File(termuxDir, "themes"), colors,
            home);

        Assert.assertTrue(store.selectTheme(TerminalTheme.PROPERTY_THEME_DARK, "mocha"));
        String content = new String(Files.readAllBytes(colors.toPath()), StandardCharsets.UTF_8);
        Assert.assertTrue(content.contains("theme-dark=mocha"));
    }

    @Test
    public void selectThemeRejectsCreateThroughEscapingAncestorSymlink() throws Exception {
        File dir = tempDir();
        File home = new File(dir, "home");
        File outside = new File(dir, "outside");
        Assert.assertTrue(home.mkdirs());
        Assert.assertTrue(outside.mkdirs());
        Files.createSymbolicLink(new File(home, ".termux").toPath(), outside.toPath());
        File colors = new File(home, ".termux/colors.properties");
        TerminalThemeStore store = new TerminalThemeStore(new File(home, ".termux/themes"), colors,
            home);

        Assert.assertFalse(store.selectTheme(TerminalTheme.PROPERTY_THEME_DARK, "mocha"));
        Assert.assertFalse(new File(outside, "colors.properties").exists());
    }

    @Test
    public void rejectsOversizedColorsPropertiesWithoutChangingFile() throws Exception {
        File dir = tempDir();
        StringBuilder content = new StringBuilder("color0=#112233\n");
        while (content.length() <= TerminalTheme.MAX_THEME_FILE_BYTES) content.append("#\n");
        File colors = write(new File(dir, "colors.properties"), content.toString());
        Assert.assertTrue(colors.length() > TerminalTheme.MAX_THEME_FILE_BYTES);
        TerminalThemeStore store = new TerminalThemeStore(new File(dir, "themes"), colors);

        Assert.assertFalse(store.selectTheme(TerminalTheme.PROPERTY_THEME_DARK, "mocha"));
        Assert.assertFalse(store.selectTheme(TerminalTheme.PROPERTY_THEME_DARK, ""));
        String unchanged = new String(Files.readAllBytes(colors.toPath()), StandardCharsets.US_ASCII);
        Assert.assertEquals(content.toString(), unchanged);
    }

}
