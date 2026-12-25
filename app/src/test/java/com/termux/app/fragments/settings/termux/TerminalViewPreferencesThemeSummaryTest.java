package com.termux.app.fragments.settings.termux;

import android.content.Context;

import androidx.preference.Preference;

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
public class TerminalViewPreferencesThemeSummaryTest {

    @Test
    public void refreshesBothThemeSummariesWhenCoexistenceClears() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        File dir = Files.createTempDirectory("termux-theme-summary-test").toFile();
        File colors = new File(dir, "colors.properties");
        Files.write(colors.toPath(),
            "color0=#112233\ntheme-light=latte\ntheme-dark=mocha\n"
                .getBytes(StandardCharsets.US_ASCII));
        TerminalThemeStore store = new TerminalThemeStore(new File(dir, "themes"), colors);
        Preference light = new Preference(context);
        light.setSummary("light help");
        Preference dark = new Preference(context);
        dark.setSummary("dark help");
        List<TerminalViewPreferencesFragment.ThemePreference> controls = new ArrayList<>();
        controls.add(new TerminalViewPreferencesFragment.ThemePreference(
            light, TerminalTheme.PROPERTY_THEME_LIGHT, TerminalTheme.Mode.LIGHT, light.getSummary()));
        controls.add(new TerminalViewPreferencesFragment.ThemePreference(
            dark, TerminalTheme.PROPERTY_THEME_DARK, TerminalTheme.Mode.DARK, dark.getSummary()));

        TerminalViewPreferencesFragment.updateThemeSummaries(context, store, controls);
        String warning = context.getString(R.string.termux_theme_coexistence_warning);
        Assert.assertTrue(light.getSummary().toString().contains(warning));
        Assert.assertTrue(dark.getSummary().toString().contains(warning));
        Assert.assertTrue(light.getSummary().toString().contains("light help"));
        Assert.assertTrue(dark.getSummary().toString().contains("dark help"));

        Assert.assertTrue(store.selectTheme(TerminalTheme.PROPERTY_THEME_LIGHT, ""));
        Assert.assertTrue(store.selectTheme(TerminalTheme.PROPERTY_THEME_DARK, ""));
        TerminalViewPreferencesFragment.updateThemeSummaries(context, store, controls);
        Assert.assertFalse(light.getSummary().toString().contains(warning));
        Assert.assertFalse(dark.getSummary().toString().contains(warning));
        Assert.assertTrue(light.getSummary().toString().contains("light help"));
        Assert.assertTrue(dark.getSummary().toString().contains("dark help"));
    }

}
