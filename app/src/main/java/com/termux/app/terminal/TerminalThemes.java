package com.termux.app.terminal;

import android.content.Context;

import com.termux.shared.logger.Logger;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.shared.termux.settings.properties.TermuxSharedProperties;
import com.termux.shared.theme.NightMode;
import com.termux.shared.theme.ThemeUtils;
import com.termux.terminal.TerminalColors;
import com.termux.terminal.TerminalTheme;

import java.io.File;
import java.util.Properties;

/** Loads the configured terminal palette for the resolved terminal light/dark mode. */
public final class TerminalThemes {

    private static final String LOG_TAG = "TerminalThemes";

    private TerminalThemes() {}

    /** Chosen palette and dark-mode flag, both derived from the resolved terminal mode. */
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
        return apply(context, termuxProperties, themesDir, fallbackColorsFile,
            TermuxConstants.TERMUX_FILES_DIR);
    }

    public static Result apply(Context context, Properties termuxProperties,
                               File themesDir, File fallbackColorsFile, File allowedRoot) {
        boolean dark = resolveTerminalDark(context, termuxProperties);
        return apply(themesDir, fallbackColorsFile, dark, allowedRoot);
    }

    public static Result apply(File themesDir, File colorsPropertiesFile, boolean terminalDark) {
        return apply(themesDir, colorsPropertiesFile, terminalDark, null);
    }

    public static Result apply(File themesDir, File colorsPropertiesFile, boolean terminalDark,
                               File allowedRoot) {
        TerminalTheme.Resolution resolution = TerminalTheme.resolve(
            themesDir, colorsPropertiesFile, terminalDark, allowedRoot);
        for (String warning : resolution.warnings) {
            Logger.logWarn(LOG_TAG, warning);
        }
        TerminalColors.COLOR_SCHEME.setDefaultColors(resolution.colors);
        return new Result(resolution.colors, terminalDark);
    }

    static boolean resolveTerminalDark(Context context, Properties termuxProperties) {
        String raw = termuxProperties == null ? null
            : termuxProperties.getProperty(TermuxPropertyConstants.KEY_NIGHT_MODE_TERMINAL);
        String mode = TermuxSharedProperties.getNightModeTerminalInternalPropertyValueFromValue(
            raw == null ? null : raw.trim());
        switch (mode) {
            case TermuxPropertyConstants.IVALUE_NIGHT_MODE_TERMINAL_LIGHT:
                return false;
            case TermuxPropertyConstants.IVALUE_NIGHT_MODE_TERMINAL_SYSTEM:
                return ThemeUtils.isNightModeEnabled(context);
            case TermuxPropertyConstants.IVALUE_NIGHT_MODE_TERMINAL_FOLLOW_UI:
                return ThemeUtils.shouldEnableDarkTheme(context, resolveUiNightMode(termuxProperties));
            case TermuxPropertyConstants.IVALUE_NIGHT_MODE_TERMINAL_DARK:
            default:
                return true;
        }
    }

    private static String resolveUiNightMode(Properties termuxProperties) {
        String nightMode = termuxProperties == null ? null
            : termuxProperties.getProperty(TermuxPropertyConstants.KEY_NIGHT_MODE);
        if (nightMode == null) return NightMode.getAppNightMode().getName();
        return TermuxSharedProperties.getNightModeInternalPropertyValueFromValue(nightMode.trim());
    }

}
