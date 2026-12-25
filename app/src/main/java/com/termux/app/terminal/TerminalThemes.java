package com.termux.app.terminal;

import android.content.Context;

import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.shared.termux.settings.properties.TermuxSharedProperties;
import com.termux.shared.theme.NightMode;
import com.termux.shared.theme.ThemeUtils;
import com.termux.terminal.TerminalColors;
import com.termux.terminal.TerminalTheme;

import java.io.File;
import java.util.Properties;

/** Loads the configured light/dark Termux theme for the current night mode into the palette. */
public final class TerminalThemes {

    private TerminalThemes() {}

    /** Chosen palette and dark-mode flag, both derived from the same night-mode decision. */
    public static final class Result {
        public final int[] colors;
        public final boolean dark;

        private Result(int[] colors, boolean dark) {
            this.colors = colors;
            this.dark = dark;
        }
    }

    public static Result apply(Context context, Properties termuxProperties) {
        return apply(context, termuxProperties, TermuxConstants.TERMUX_THEMES_DIR,
            TermuxConstants.TERMUX_COLOR_PROPERTIES_FILE);
    }

    public static Result apply(Context context, Properties termuxProperties,
                               File themesDir, File fallbackColorsFile) {
        String nightMode = termuxProperties == null
            ? null : termuxProperties.getProperty(TermuxPropertyConstants.KEY_NIGHT_MODE);
        if (nightMode == null) {
            nightMode = NightMode.getAppNightMode().getName();
        } else {
            nightMode = TermuxSharedProperties.getNightModeInternalPropertyValueFromValue(nightMode.trim());
        }
        boolean dark = ThemeUtils.shouldEnableDarkTheme(context, nightMode);
        return apply(termuxProperties, themesDir, fallbackColorsFile, dark);
    }

    public static Result apply(Properties termuxProperties, File themesDir,
                               File fallbackColorsFile, boolean dark) {
        String lightTheme = getProperty(termuxProperties, TermuxPropertyConstants.KEY_THEME_LIGHT);
        String darkTheme = getProperty(termuxProperties, TermuxPropertyConstants.KEY_THEME_DARK);
        int[] colors = TerminalTheme.selectColors(themesDir, lightTheme, darkTheme, dark, fallbackColorsFile);
        TerminalColors.COLOR_SCHEME.setDefaultColors(colors);
        return new Result(colors, dark);
    }

    private static String getProperty(Properties properties, String key) {
        return properties == null ? null : properties.getProperty(key);
    }

}
