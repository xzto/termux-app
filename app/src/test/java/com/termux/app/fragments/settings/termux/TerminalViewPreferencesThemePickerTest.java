package com.termux.app.fragments.settings.termux;

import android.content.Context;

import com.termux.R;
import com.termux.terminal.TerminalTheme;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class TerminalViewPreferencesThemePickerTest {

    @Test
    public void includesUnavailableCurrentThemeAsCheckedChoiceAndKeepsClearing() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        File dir = Files.createTempDirectory("termux-theme-picker-test").toFile();
        File themes = new File(dir, "themes");
        themes.mkdirs();
        Files.write(new File(themes, "latte.properties").toPath(),
            "mode=light\nbackground=#ffffff\n".getBytes(StandardCharsets.US_ASCII));
        Files.write(new File(themes, "mocha.properties").toPath(),
            "mode=dark\nbackground=#000000\n".getBytes(StandardCharsets.US_ASCII));
        File colors = new File(dir, "colors.properties");
        Files.write(colors.toPath(),
            "theme-light=deleted\ntheme-dark=mocha\n".getBytes(StandardCharsets.US_ASCII));
        TerminalThemeStore store = new TerminalThemeStore(themes, colors);

        List<String> lightValues = new ArrayList<>();
        List<CharSequence> lightLabels = new ArrayList<>();
        int lightChecked = TerminalViewPreferencesFragment.buildThemeChoices(context,
            lightValues, lightLabels, store.listForMode(TerminalTheme.Mode.LIGHT), "deleted");
        Assert.assertEquals("", lightValues.get(0));
        Assert.assertEquals("deleted", lightValues.get(lightChecked));
        Assert.assertEquals(context.getString(R.string.termux_theme_unavailable, "deleted"),
            lightLabels.get(lightChecked).toString());

        List<String> latteValues = new ArrayList<>();
        List<CharSequence> latteLabels = new ArrayList<>();
        int latteChecked = TerminalViewPreferencesFragment.buildThemeChoices(context,
            latteValues, latteLabels, store.listForMode(TerminalTheme.Mode.LIGHT), "latte");
        Assert.assertEquals(lightValues.size() - 1, latteValues.size());
        Assert.assertEquals("latte", latteValues.get(latteChecked));

        List<String> darkValues = new ArrayList<>();
        List<CharSequence> darkLabels = new ArrayList<>();
        int darkChecked = TerminalViewPreferencesFragment.buildThemeChoices(context,
            darkValues, darkLabels, store.listForMode(TerminalTheme.Mode.DARK), "latte");
        Assert.assertEquals("latte", darkValues.get(darkChecked));
        Assert.assertEquals(context.getString(R.string.termux_theme_unavailable, "latte"),
            darkLabels.get(darkChecked).toString());

        List<String> noneValues = new ArrayList<>();
        List<CharSequence> noneLabels = new ArrayList<>();
        Assert.assertEquals(0, TerminalViewPreferencesFragment.buildThemeChoices(context,
            noneValues, noneLabels, store.listForMode(TerminalTheme.Mode.LIGHT), null));
        Assert.assertTrue(store.selectTheme(TerminalTheme.PROPERTY_THEME_LIGHT, noneValues.get(0)));
        TerminalTheme.ColorsPropertiesMetadata metadata = store.readMetadata();
        Assert.assertNotNull(metadata);
        Assert.assertNull(metadata.themeLight);
        Assert.assertEquals("mocha", metadata.themeDark);
    }

}
