package com.termux.app.fragments.settings.termux;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.extrakeys.ExtraKeysConstants;
import com.termux.shared.termux.extrakeys.ExtraKeysInfo;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.shared.termux.settings.properties.TermuxSharedProperties;
import com.termux.terminal.TerminalKeyRemap;
import com.termux.terminal.TerminalTheme;

import java.io.File;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Metadata, defaults and validation for the user-editable keys supported in `termux.properties`.
 *
 * This covers every key in {@link TermuxPropertyConstants#TERMUX_APP_PROPERTIES_LIST}, including
 * `allow-external-apps`. Internal SharedPreferences-only settings such as logging, soft keyboard
 * toggles, font size and the debug Ghostty backend toggle remain in their existing preference
 * stores. The deprecated `use-black-ui` key is intentionally not exposed because it is migrated
 * to `night-mode` when properties are read from disk.
 */
public final class TermuxPropertySpec {

    public enum ValueType {
        BOOLEAN,
        INTEGER,
        FLOAT,
        CHOICE,
        EXTRA_KEYS,
        SHORTCUT,
        KEY_REMAP,
        DIRECTORY,
        THEME_NAME
    }

    private static final Map<String, TermuxPropertySpec> SPECS = buildSpecs();

    public final String key;
    public final ValueType type;
    public final String defaultValue;
    public final String[] choices;
    public final double min;
    public final double max;

    private TermuxPropertySpec(@NonNull String key, @NonNull ValueType type,
                               @NonNull String defaultValue, @Nullable String[] choices,
                               double min, double max) {
        this.key = key;
        this.type = type;
        this.defaultValue = defaultValue;
        this.choices = choices;
        this.min = min;
        this.max = max;
    }

    @Nullable
    public static TermuxPropertySpec get(@Nullable String key) {
        if (key == null) return null;
        return SPECS.get(key);
    }

    @NonNull
    public static Map<String, TermuxPropertySpec> getSpecs() {
        return SPECS;
    }

    @Nullable
    public static String normalizeChoice(@NonNull TermuxPropertySpec spec, @Nullable String value) {
        if (spec.choices == null || value == null) return null;
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        for (String choice : spec.choices) {
            if (choice.equals(normalized)) return choice;
        }
        return null;
    }

    /**
     * Validate a literal value for a property key.
     *
     * @param key The property key.
     * @param value The literal value.
     * @param extraKeysStyle The effective `extra-keys-style` value used while validating
     *                       `extra-keys`.
     * @return Returns an error message if the value is invalid, otherwise {@code null}.
     */
    @Nullable
    public static String validate(@Nullable String key, @Nullable String value,
                                  @Nullable String extraKeysStyle) {
        TermuxPropertySpec spec = get(key);
        if (spec == null) return "Unknown property key: " + key;

        String trimmed = value == null ? "" : value.trim();

        switch (spec.type) {
            case BOOLEAN:
                if ("true".equalsIgnoreCase(trimmed) || "false".equalsIgnoreCase(trimmed)) return null;
                return "Value for \"" + key + "\" must be true or false.";

            case INTEGER: {
                if (trimmed.isEmpty()) return "Value for \"" + key + "\" is required.";
                int parsed;
                try {
                    parsed = Integer.parseInt(trimmed);
                } catch (NumberFormatException e) {
                    return "Value for \"" + key + "\" must be a whole number.";
                }
                if (spec.key.equals(TermuxPropertyConstants.KEY_TERMINAL_CURSOR_BLINK_RATE) && parsed == 0) {
                    return null;
                }
                if (parsed < spec.min || parsed > spec.max) {
                    return "Value for \"" + key + "\" must be between " + (int) spec.min + " and "
                        + (int) spec.max + ".";
                }
                return null;
            }

            case FLOAT: {
                if (trimmed.isEmpty()) return "Value for \"" + key + "\" is required.";
                float parsed;
                try {
                    parsed = Float.parseFloat(trimmed);
                } catch (NumberFormatException e) {
                    return "Value for \"" + key + "\" must be a number.";
                }
                if (Float.isNaN(parsed) || Float.isInfinite(parsed) || parsed < spec.min || parsed > spec.max) {
                    return "Value for \"" + key + "\" must be between " + spec.min + " and "
                        + spec.max + ".";
                }
                return null;
            }

            case CHOICE:
                if (normalizeChoice(spec, trimmed) != null) return null;
                return "Value for \"" + key + "\" must be one of: " + joinChoices(spec.choices) + ".";

            case EXTRA_KEYS: {
                if (trimmed.isEmpty()) return "Extra keys cannot be empty.";
                String style = extraKeysStyle == null ? TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS_STYLE : extraKeysStyle;
                try {
                    new ExtraKeysInfo(trimmed, style, ExtraKeysConstants.CONTROL_CHARS_ALIASES);
                    return null;
                } catch (Exception e) {
                    return "Invalid extra-keys JSON: " + e.getMessage();
                }
            }

            case SHORTCUT:
                if (TermuxSharedProperties.isSessionShortcutDisabled(trimmed)) return null;
                if (TermuxSharedProperties.parseSessionShortcut(spec.key, trimmed) != null) return null;
                return "Value for \"" + key + "\" must use the format Ctrl+<key>, Ctrl+Shift+<key> or "
                    + TermuxPropertyConstants.IVALUE_SHORTCUT_DISABLED + ".";

            case KEY_REMAP:
                if (TerminalKeyRemap.isDisabled(trimmed)) return null;
                try {
                    TerminalKeyRemap.parse(trimmed);
                    return null;
                } catch (IllegalArgumentException e) {
                    return "Invalid key-remap: " + e.getMessage();
                }

            case DIRECTORY: {
                if (trimmed.isEmpty()) return null;
                File directory = new File(trimmed);
                if (!directory.exists() || !directory.isDirectory() || !directory.canRead()) {
                    return "Directory for \"" + key + "\" does not exist or is not readable: " + trimmed;
                }
                return null;
            }

            case THEME_NAME:
                if (trimmed.isEmpty() || TerminalTheme.isValidThemeName(trimmed)) return null;
                return "Value for \"" + key + "\" must be a theme file name under ~/.termux/themes/.";
        }

        return null;
    }

    private static String joinChoices(@Nullable String[] choices) {
        if (choices == null || choices.length == 0) return "";
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < choices.length; i++) {
            if (i > 0) builder.append(", ");
            builder.append(choices[i]);
        }
        return builder.toString();
    }

    private static Map<String, TermuxPropertySpec> buildSpecs() {
        Map<String, TermuxPropertySpec> specs = new LinkedHashMap<>();

        addBoolean(specs, TermuxPropertyConstants.KEY_DISABLE_FILE_SHARE_RECEIVER, false);
        addBoolean(specs, TermuxPropertyConstants.KEY_DISABLE_FILE_VIEW_RECEIVER, false);
        addBoolean(specs, TermuxPropertyConstants.KEY_DISABLE_HARDWARE_KEYBOARD_SHORTCUTS, false);
        addBoolean(specs, TermuxPropertyConstants.KEY_DISABLE_TERMINAL_SESSION_CHANGE_TOAST, false);
        addBoolean(specs, TermuxPropertyConstants.KEY_ENFORCE_CHAR_BASED_INPUT, false);
        addBoolean(specs, TermuxPropertyConstants.KEY_EXTRA_KEYS_TEXT_ALL_CAPS, true);
        addBoolean(specs, TermuxPropertyConstants.KEY_HIDE_SOFT_KEYBOARD_ON_STARTUP, false);
        addBoolean(specs, TermuxPropertyConstants.KEY_RUN_TERMUX_AM_SOCKET_SERVER, true);
        addBoolean(specs, TermuxPropertyConstants.KEY_TERMINAL_NOTIFICATIONS, false);
        addBoolean(specs, TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_READS, false);
        addBoolean(specs, TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_WRITES, false);
        addBoolean(specs, TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_WRITES_ALWAYS, false);
        addBoolean(specs, TermuxPropertyConstants.KEY_TERMINAL_RESIZE_WINDOW, false);
        addBoolean(specs, TermuxPropertyConstants.KEY_TERMINAL_ONCLICK_URL_OPEN, false);
        addBoolean(specs, TermuxPropertyConstants.KEY_USE_CTRL_SPACE_WORKAROUND, false);
        addBoolean(specs, TermuxPropertyConstants.KEY_USE_FULLSCREEN, false);
        addBoolean(specs, TermuxPropertyConstants.KEY_USE_FULLSCREEN_WORKAROUND, false);
        addBoolean(specs, TermuxConstants.PROP_ALLOW_EXTERNAL_APPS, false);

        addChoice(specs, TermuxPropertyConstants.KEY_BELL_BEHAVIOUR,
            TermuxPropertyConstants.DEFAULT_VALUE_BELL_BEHAVIOUR,
            TermuxPropertyConstants.VALUE_BELL_BEHAVIOUR_VIBRATE,
            TermuxPropertyConstants.VALUE_BELL_BEHAVIOUR_BEEP,
            TermuxPropertyConstants.VALUE_BELL_BEHAVIOUR_IGNORE);

        addInteger(specs, TermuxPropertyConstants.KEY_DELETE_TMPDIR_FILES_OLDER_THAN_X_DAYS_ON_EXIT,
            TermuxPropertyConstants.DEFAULT_IVALUE_DELETE_TMPDIR_FILES_OLDER_THAN_X_DAYS_ON_EXIT,
            TermuxPropertyConstants.IVALUE_DELETE_TMPDIR_FILES_OLDER_THAN_X_DAYS_ON_EXIT_MIN,
            TermuxPropertyConstants.IVALUE_DELETE_TMPDIR_FILES_OLDER_THAN_X_DAYS_ON_EXIT_MAX);

        addInteger(specs, TermuxPropertyConstants.KEY_TERMINAL_CURSOR_BLINK_RATE,
            TermuxPropertyConstants.DEFAULT_IVALUE_TERMINAL_CURSOR_BLINK_RATE,
            TermuxPropertyConstants.IVALUE_TERMINAL_CURSOR_BLINK_RATE_MIN,
            TermuxPropertyConstants.IVALUE_TERMINAL_CURSOR_BLINK_RATE_MAX);

        addChoice(specs, TermuxPropertyConstants.KEY_TERMINAL_CURSOR_STYLE,
            TermuxPropertyConstants.VALUE_TERMINAL_CURSOR_STYLE_BLOCK,
            TermuxPropertyConstants.VALUE_TERMINAL_CURSOR_STYLE_BLOCK,
            TermuxPropertyConstants.VALUE_TERMINAL_CURSOR_STYLE_UNDERLINE,
            TermuxPropertyConstants.VALUE_TERMINAL_CURSOR_STYLE_BAR);

        addInteger(specs, TermuxPropertyConstants.KEY_TERMINAL_MARGIN_HORIZONTAL,
            TermuxPropertyConstants.DEFAULT_IVALUE_TERMINAL_MARGIN_HORIZONTAL,
            TermuxPropertyConstants.IVALUE_TERMINAL_MARGIN_HORIZONTAL_MIN,
            TermuxPropertyConstants.IVALUE_TERMINAL_MARGIN_HORIZONTAL_MAX);

        addInteger(specs, TermuxPropertyConstants.KEY_TERMINAL_MARGIN_VERTICAL,
            TermuxPropertyConstants.DEFAULT_IVALUE_TERMINAL_MARGIN_VERTICAL,
            TermuxPropertyConstants.IVALUE_TERMINAL_MARGIN_VERTICAL_MIN,
            TermuxPropertyConstants.IVALUE_TERMINAL_MARGIN_VERTICAL_MAX);

        addInteger(specs, TermuxPropertyConstants.KEY_TERMINAL_TRANSCRIPT_ROWS,
            TermuxPropertyConstants.DEFAULT_IVALUE_TERMINAL_TRANSCRIPT_ROWS,
            TermuxPropertyConstants.IVALUE_TERMINAL_TRANSCRIPT_ROWS_MIN,
            TermuxPropertyConstants.IVALUE_TERMINAL_TRANSCRIPT_ROWS_MAX);

        addFloat(specs, TermuxPropertyConstants.KEY_TERMINAL_TOOLBAR_HEIGHT_SCALE_FACTOR,
            TermuxPropertyConstants.DEFAULT_IVALUE_TERMINAL_TOOLBAR_HEIGHT_SCALE_FACTOR,
            TermuxPropertyConstants.IVALUE_TERMINAL_TOOLBAR_HEIGHT_SCALE_FACTOR_MIN,
            TermuxPropertyConstants.IVALUE_TERMINAL_TOOLBAR_HEIGHT_SCALE_FACTOR_MAX);

        addShortcut(specs, TermuxPropertyConstants.KEY_SHORTCUT_SELECT_SESSION_1, "Ctrl+Shift+1");
        addShortcut(specs, TermuxPropertyConstants.KEY_SHORTCUT_SELECT_SESSION_2, "Ctrl+Shift+2");
        addShortcut(specs, TermuxPropertyConstants.KEY_SHORTCUT_SELECT_SESSION_3, "Ctrl+Shift+3");
        addShortcut(specs, TermuxPropertyConstants.KEY_SHORTCUT_SELECT_SESSION_4, "Ctrl+Shift+4");
        addShortcut(specs, TermuxPropertyConstants.KEY_SHORTCUT_SELECT_SESSION_5, "Ctrl+Shift+5");
        addShortcut(specs, TermuxPropertyConstants.KEY_SHORTCUT_SELECT_SESSION_6, "Ctrl+Shift+6");
        addShortcut(specs, TermuxPropertyConstants.KEY_SHORTCUT_SELECT_SESSION_7, "Ctrl+Shift+7");
        addShortcut(specs, TermuxPropertyConstants.KEY_SHORTCUT_SELECT_SESSION_8, "Ctrl+Shift+8");
        addShortcut(specs, TermuxPropertyConstants.KEY_SHORTCUT_SELECT_SESSION_9, "Ctrl+Shift+9");
        addShortcut(specs, TermuxPropertyConstants.KEY_SHORTCUT_SELECT_SESSION_0, "Ctrl+Shift+0");

        addShortcut(specs, TermuxPropertyConstants.KEY_SHORTCUT_CREATE_SESSION);
        addShortcut(specs, TermuxPropertyConstants.KEY_SHORTCUT_NEXT_SESSION);
        addShortcut(specs, TermuxPropertyConstants.KEY_SHORTCUT_PREVIOUS_SESSION);
        addShortcut(specs, TermuxPropertyConstants.KEY_SHORTCUT_RENAME_SESSION);
        addShortcut(specs, TermuxPropertyConstants.KEY_SHORTCUT_SESSION_MANAGER);
        addShortcut(specs, TermuxPropertyConstants.KEY_SHORTCUT_KILL_SESSION);

        addKeyRemap(specs, TermuxPropertyConstants.KEY_KEY_REMAP,
            TermuxPropertyConstants.DEFAULT_IVALUE_KEY_REMAP);

        addChoice(specs, TermuxPropertyConstants.KEY_BACK_KEY_BEHAVIOUR,
            TermuxPropertyConstants.DEFAULT_IVALUE_BACK_KEY_BEHAVIOUR,
            TermuxPropertyConstants.IVALUE_BACK_KEY_BEHAVIOUR_BACK,
            TermuxPropertyConstants.IVALUE_BACK_KEY_BEHAVIOUR_ESCAPE);

        addDirectory(specs, TermuxPropertyConstants.KEY_DEFAULT_WORKING_DIRECTORY,
            TermuxPropertyConstants.DEFAULT_IVALUE_DEFAULT_WORKING_DIRECTORY);

        addExtraKeys(specs, TermuxPropertyConstants.KEY_EXTRA_KEYS,
            TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS);

        addChoice(specs, TermuxPropertyConstants.KEY_EXTRA_KEYS_STYLE,
            TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS_STYLE,
            TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS_STYLE,
            "arrows-only", "arrows-all", "all", "none");

        addChoice(specs, TermuxPropertyConstants.KEY_NIGHT_MODE,
            TermuxPropertyConstants.DEFAULT_IVALUE_NIGHT_MODE,
            TermuxPropertyConstants.IVALUE_NIGHT_MODE_TRUE,
            TermuxPropertyConstants.IVALUE_NIGHT_MODE_FALSE,
            TermuxPropertyConstants.IVALUE_NIGHT_MODE_SYSTEM);

        addThemeName(specs, TermuxPropertyConstants.KEY_THEME_LIGHT,
            TermuxPropertyConstants.DEFAULT_IVALUE_THEME_LIGHT);
        addThemeName(specs, TermuxPropertyConstants.KEY_THEME_DARK,
            TermuxPropertyConstants.DEFAULT_IVALUE_THEME_DARK);

        addChoice(specs, TermuxPropertyConstants.KEY_SOFT_KEYBOARD_TOGGLE_BEHAVIOUR,
            TermuxPropertyConstants.DEFAULT_IVALUE_SOFT_KEYBOARD_TOGGLE_BEHAVIOUR,
            TermuxPropertyConstants.IVALUE_SOFT_KEYBOARD_TOGGLE_BEHAVIOUR_SHOW_HIDE,
            TermuxPropertyConstants.IVALUE_SOFT_KEYBOARD_TOGGLE_BEHAVIOUR_ENABLE_DISABLE);

        addChoice(specs, TermuxPropertyConstants.KEY_VOLUME_KEYS_BEHAVIOUR,
            TermuxPropertyConstants.DEFAULT_IVALUE_VOLUME_KEYS_BEHAVIOUR,
            TermuxPropertyConstants.IVALUE_VOLUME_KEY_BEHAVIOUR_VIRTUAL,
            TermuxPropertyConstants.IVALUE_VOLUME_KEY_BEHAVIOUR_VOLUME);

        return Collections.unmodifiableMap(specs);
    }

    private static void addBoolean(@NonNull Map<String, TermuxPropertySpec> specs,
                                   @NonNull String key, boolean defaultValue) {
        specs.put(key, new TermuxPropertySpec(key, ValueType.BOOLEAN,
            String.valueOf(defaultValue), null, 0, 0));
    }

    private static void addInteger(@NonNull Map<String, TermuxPropertySpec> specs,
                                   @NonNull String key, int defaultValue, int min, int max) {
        specs.put(key, new TermuxPropertySpec(key, ValueType.INTEGER,
            String.valueOf(defaultValue), null, min, max));
    }

    private static void addFloat(@NonNull Map<String, TermuxPropertySpec> specs,
                                 @NonNull String key, float defaultValue, float min, float max) {
        specs.put(key, new TermuxPropertySpec(key, ValueType.FLOAT,
            String.valueOf(defaultValue), null, min, max));
    }

    private static void addChoice(@NonNull Map<String, TermuxPropertySpec> specs,
                                  @NonNull String key, @NonNull String defaultValue,
                                  @NonNull String... choices) {
        specs.put(key, new TermuxPropertySpec(key, ValueType.CHOICE,
            defaultValue, Arrays.copyOf(choices, choices.length), 0, 0));
    }

    private static void addExtraKeys(@NonNull Map<String, TermuxPropertySpec> specs,
                                     @NonNull String key, @NonNull String defaultValue) {
        specs.put(key, new TermuxPropertySpec(key, ValueType.EXTRA_KEYS,
            defaultValue, null, 0, 0));
    }

    private static void addShortcut(@NonNull Map<String, TermuxPropertySpec> specs,
                                    @NonNull String key) {
        addShortcut(specs, key, "");
    }

    private static void addShortcut(@NonNull Map<String, TermuxPropertySpec> specs,
                                    @NonNull String key, @NonNull String defaultValue) {
        specs.put(key, new TermuxPropertySpec(key, ValueType.SHORTCUT,
            defaultValue, null, 0, 0));
    }

    private static void addKeyRemap(@NonNull Map<String, TermuxPropertySpec> specs,
                                    @NonNull String key, @NonNull String defaultValue) {
        specs.put(key, new TermuxPropertySpec(key, ValueType.KEY_REMAP,
            defaultValue, null, 0, 0));
    }

    private static void addDirectory(@NonNull Map<String, TermuxPropertySpec> specs,
                                     @NonNull String key, @NonNull String defaultValue) {
        specs.put(key, new TermuxPropertySpec(key, ValueType.DIRECTORY,
            defaultValue, null, 0, 0));
    }

    private static void addThemeName(@NonNull Map<String, TermuxPropertySpec> specs,
                                     @NonNull String key, @NonNull String defaultValue) {
        specs.put(key, new TermuxPropertySpec(key, ValueType.THEME_NAME,
            defaultValue, null, 0, 0));
    }

}
