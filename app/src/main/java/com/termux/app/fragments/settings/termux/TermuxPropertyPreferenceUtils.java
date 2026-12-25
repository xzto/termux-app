package com.termux.app.fragments.settings.termux;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.preference.EditTextPreference;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceGroup;
import androidx.preference.PreferenceScreen;
import androidx.preference.SwitchPreferenceCompat;

import com.termux.R;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.terminal.TerminalKeyRemap;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

final class TermuxPropertyPreferenceUtils {

    static final String KEY_RESET_PROPERTIES = "reset_properties";

    private TermuxPropertyPreferenceUtils() {}

    static void configurePreferences(@NonNull PreferenceFragmentCompat fragment,
                                     @NonNull TermuxPropertiesDataStore dataStore) {
        PreferenceScreen screen = fragment.getPreferenceScreen();
        if (screen == null) return;

        configureGroup(screen, fragment, dataStore);

        Preference resetPreference = fragment.findPreference(KEY_RESET_PROPERTIES);
        if (resetPreference != null) {
            configureResetPreference(fragment, screen, dataStore, resetPreference);
        }
    }

    private static void configureGroup(@NonNull PreferenceGroup group,
                                       @NonNull PreferenceFragmentCompat fragment,
                                       @NonNull TermuxPropertiesDataStore dataStore) {
        for (int i = 0; i < group.getPreferenceCount(); i++) {
            Preference preference = group.getPreference(i);
            if (preference instanceof PreferenceGroup) {
                configureGroup((PreferenceGroup) preference, fragment, dataStore);
            } else {
                configurePreference(preference, dataStore);
            }
        }
    }

    private static void configurePreference(@NonNull Preference preference,
                                            @NonNull TermuxPropertiesDataStore dataStore) {
        TermuxPropertySpec spec = TermuxPropertySpec.get(preference.getKey());
        if (spec == null) return;

        if (preference instanceof EditTextPreference) {
            configureEditTextPreference((EditTextPreference) preference, spec, dataStore);
        } else if (preference instanceof ListPreference) {
            configureListPreference((ListPreference) preference);
        } else if (preference instanceof SwitchPreferenceCompat) {
            // Switch state and summaryOn/summaryOff are handled by the widget and XML.
        }
    }

    private static void configureEditTextPreference(@NonNull EditTextPreference preference,
                                                    @NonNull TermuxPropertySpec spec,
                                                    @NonNull TermuxPropertiesDataStore dataStore) {
        final CharSequence help = preference.getSummary();
        preference.setOnBindEditTextListener(editText -> configureEditText(editText, spec));
        preference.setSummaryProvider(pref -> buildSummary(
            ((EditTextPreference) pref).getText(), help, spec));
        preference.setOnPreferenceChangeListener((pref, newValue) -> {
            String value = newValue == null ? "" : newValue.toString();
            String error = TermuxPropertySpec.validate(spec.key, value, getExtraKeysStyle(dataStore));
            if (error != null) {
                Context context = pref.getContext();
                if (context != null) {
                    Toast.makeText(context, error, Toast.LENGTH_LONG).show();
                }
                return false;
            }
            return true;
        });
    }

    private static void configureListPreference(@NonNull ListPreference preference) {
        final CharSequence help = preference.getSummary();
        preference.setSummaryProvider(pref -> {
            ListPreference listPreference = (ListPreference) pref;
            CharSequence entry = listPreference.getEntry();
            String current = entry != null ? entry.toString() : listPreference.getValue();
            return buildSummary(current, help, null);
        });
    }

    static void configureEditText(@NonNull EditText editText, @NonNull TermuxPropertySpec spec) {
        editText.setSingleLine(spec.type != TermuxPropertySpec.ValueType.EXTRA_KEYS
            && spec.type != TermuxPropertySpec.ValueType.KEY_REMAP);
        switch (spec.type) {
            case INTEGER:
                editText.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
                break;
            case FLOAT:
                editText.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL
                    | InputType.TYPE_NUMBER_FLAG_SIGNED);
                break;
            case EXTRA_KEYS:
                editText.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
                editText.setMinLines(5);
                editText.setHorizontallyScrolling(false);
                editText.setGravity(Gravity.TOP | Gravity.START);
                editText.setTypeface(Typeface.MONOSPACE);
                editText.setHint(TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS);
                break;
            case SHORTCUT:
                editText.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
                editText.setHint(spec.defaultValue.isEmpty()
                    ? "Ctrl+<key>, Ctrl+Shift+<key> or disabled"
                    : spec.defaultValue + " / " + TermuxPropertyConstants.IVALUE_SHORTCUT_DISABLED);
                break;
            case KEY_REMAP:
                editText.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
                editText.setMinLines(3);
                editText.setHorizontallyScrolling(false);
                editText.setGravity(Gravity.TOP | Gravity.START);
                editText.setTypeface(Typeface.MONOSPACE);
                editText.setHint("ctrl+backspace=alt+backspace\nctrl+shift+c=copy\ndisabled");
                break;
            case DIRECTORY:
                editText.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
                editText.setHint(spec.defaultValue);
                break;
            default:
                editText.setInputType(InputType.TYPE_CLASS_TEXT);
                break;
        }
    }

    private static String getExtraKeysStyle(@NonNull TermuxPropertiesDataStore dataStore) {
        String style = dataStore.getString(TermuxPropertyConstants.KEY_EXTRA_KEYS_STYLE,
            TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS_STYLE);
        return style != null ? style : TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS_STYLE;
    }

    private static String buildSummary(String current, CharSequence help, TermuxPropertySpec spec) {
        String value = current == null ? "" : current;
        boolean shortcut = spec != null && spec.type == TermuxPropertySpec.ValueType.SHORTCUT;
        boolean keyRemap = spec != null && spec.type == TermuxPropertySpec.ValueType.KEY_REMAP;
        if ((shortcut && (value.isEmpty()
                || TermuxPropertyConstants.IVALUE_SHORTCUT_DISABLED.equalsIgnoreCase(value)))
            || (keyRemap && TerminalKeyRemap.isDisabled(value))) {
            value = "Disabled";
        } else if (value.isEmpty()) {
            value = "Default";
        }
        if (help == null || help.length() == 0) return value;
        return value + "\n" + help;
    }

    private static void configureResetPreference(@NonNull PreferenceFragmentCompat fragment,
                                                 @NonNull PreferenceScreen screen,
                                                 @NonNull TermuxPropertiesDataStore dataStore,
                                                 @NonNull Preference resetPreference) {
        resetPreference.setOnPreferenceClickListener(preference -> {
            Context context = fragment.getContext();
            if (context == null) return true;

            new AlertDialog.Builder(context)
                .setTitle(R.string.termux_reset_properties_title)
                .setMessage(R.string.termux_reset_properties_message)
                .setPositiveButton(R.string.termux_reset_properties_action, (dialog, which) -> {
                    List<String> keys = new ArrayList<>(collectTermuxPropertyKeys(screen));
                    if (dataStore.resetProperties(keys)) {
                        Activity activity = fragment.getActivity();
                        if (activity != null) activity.recreate();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
            return true;
        });
    }

    @NonNull
    private static Set<String> collectTermuxPropertyKeys(@NonNull PreferenceGroup group) {
        Set<String> keys = new LinkedHashSet<>();
        collectTermuxPropertyKeys(group, keys);
        return keys;
    }

    private static void collectTermuxPropertyKeys(@NonNull PreferenceGroup group,
                                                  @NonNull Set<String> keys) {
        for (int i = 0; i < group.getPreferenceCount(); i++) {
            Preference preference = group.getPreference(i);
            if (preference instanceof PreferenceGroup) {
                collectTermuxPropertyKeys((PreferenceGroup) preference, keys);
            } else if (TermuxPropertySpec.get(preference.getKey()) != null) {
                keys.add(preference.getKey());
            }
        }
    }

}
