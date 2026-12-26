package com.termux.app.fragments.settings.termux;

import android.app.AlertDialog;
import android.content.Context;
import android.os.Bundle;

import androidx.annotation.Keep;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceManager;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import com.termux.terminal.TerminalTheme;

import java.util.ArrayList;
import java.util.List;

@Keep
public class TerminalViewPreferencesFragment extends PreferenceFragmentCompat {

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        Context context = getContext();
        if (context == null) return;

        TerminalViewPreferencesDataStore dataStore = TerminalViewPreferencesDataStore.getInstance(context);
        PreferenceManager preferenceManager = getPreferenceManager();
        preferenceManager.setPreferenceDataStore(dataStore);

        setPreferencesFromResource(R.xml.termux_terminal_view_preferences, rootKey);

        TermuxPropertyPreferenceUtils.configurePreferences(this, dataStore);
        configureThemePreferences(context);
    }

    private void configureThemePreferences(Context context) {
        TerminalThemeStore store = new TerminalThemeStore(
            TermuxConstants.TERMUX_THEMES_DIR, TermuxConstants.TERMUX_COLOR_PROPERTIES_FILE,
            TermuxConstants.TERMUX_FILES_DIR);
        List<ThemePreference> themePreferences = new ArrayList<>();
        addThemePreference(context, store, themePreferences, "theme-light",
            TerminalTheme.PROPERTY_THEME_LIGHT, TerminalTheme.Mode.LIGHT);
        addThemePreference(context, store, themePreferences, "theme-dark",
            TerminalTheme.PROPERTY_THEME_DARK, TerminalTheme.Mode.DARK);
        updateThemeSummaries(context, store, themePreferences);
    }

    private void addThemePreference(Context context, TerminalThemeStore store,
                                    List<ThemePreference> themePreferences,
                                    String preferenceKey, String propertyKey,
                                    TerminalTheme.Mode mode) {
        Preference preference = findPreference(preferenceKey);
        if (preference == null) return;
        ThemePreference control = new ThemePreference(preference, propertyKey, mode,
            preference.getSummary());
        themePreferences.add(control);
        preference.setOnPreferenceClickListener(pref -> {
            showThemePicker(context, store, control, themePreferences);
            return true;
        });
    }

    private void showThemePicker(Context context, TerminalThemeStore store,
                                 ThemePreference control, List<ThemePreference> themePreferences) {
        List<String> values = new ArrayList<>();
        List<CharSequence> labels = new ArrayList<>();
        String current = selectedTheme(store, control.propertyKey);
        int checked = buildThemeChoices(context, values, labels,
            store.listForMode(control.mode), current);
        new AlertDialog.Builder(context)
            .setTitle(control.preference.getTitle())
            .setSingleChoiceItems(labels.toArray(new CharSequence[0]), checked,
                (dialog, which) -> {
                    if (store.selectTheme(control.propertyKey, values.get(which))) {
                        dialog.dismiss();
                        TermuxActivity.updateTermuxActivityStyling(context, true);
                        updateThemeSummaries(context, store, themePreferences);
                    }
                })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    static int buildThemeChoices(Context context, List<String> values,
                                 List<CharSequence> labels,
                                 List<TerminalTheme.ThemeInfo> themes, String current) {
        values.add("");
        labels.add(context.getString(R.string.termux_theme_none));
        for (TerminalTheme.ThemeInfo info : themes) {
            values.add(info.name);
            labels.add(info.name);
        }
        String selected = current == null ? "" : current;
        int checked = values.indexOf(selected);
        if (checked < 0) {
            values.add(selected);
            labels.add(context.getString(R.string.termux_theme_unavailable, selected));
            checked = values.size() - 1;
        }
        return checked;
    }

    static void updateThemeSummaries(Context context, TerminalThemeStore store,
                                     List<ThemePreference> themePreferences) {
        for (ThemePreference control : themePreferences) {
            updateThemeSummary(context, store, control);
        }
    }

    private static void updateThemeSummary(Context context, TerminalThemeStore store,
                                           ThemePreference control) {
        String current = selectedTheme(store, control.propertyKey);
        String label = current == null || current.isEmpty()
            ? context.getString(R.string.termux_theme_none) : current;
        StringBuilder summary = new StringBuilder(label);
        if (control.help != null && control.help.length() > 0) {
            summary.append("\n").append(control.help);
        }
        TerminalTheme.ColorsPropertiesMetadata metadata = store.readMetadata();
        if (metadata != null && metadata.themeKeysWithLooseColors) {
            summary.append("\n").append(context.getString(R.string.termux_theme_coexistence_warning));
        }
        control.preference.setSummary(summary.toString());
    }

    static final class ThemePreference {
        final Preference preference;
        final String propertyKey;
        final TerminalTheme.Mode mode;
        final CharSequence help;

        ThemePreference(Preference preference, String propertyKey, TerminalTheme.Mode mode,
                        CharSequence help) {
            this.preference = preference;
            this.propertyKey = propertyKey;
            this.mode = mode;
            this.help = help;
        }
    }

    private static String selectedTheme(TerminalThemeStore store, String propertyKey) {
        TerminalTheme.ColorsPropertiesMetadata metadata = store.readMetadata();
        if (metadata == null) return null;
        return TerminalTheme.PROPERTY_THEME_LIGHT.equals(propertyKey)
            ? metadata.themeLight : metadata.themeDark;
    }

}

class TerminalViewPreferencesDataStore extends TermuxPropertiesDataStore {

    private final TermuxAppSharedPreferences mPreferences;

    private static TerminalViewPreferencesDataStore mInstance;

    private TerminalViewPreferencesDataStore(Context context) {
        super(context);
        mPreferences = TermuxAppSharedPreferences.build(context, true);
    }

    public static synchronized TerminalViewPreferencesDataStore getInstance(Context context) {
        if (mInstance == null) {
            mInstance = new TerminalViewPreferencesDataStore(context);
        }
        return mInstance;
    }



    @Override
    public void putBoolean(String key, boolean value) {
        if (key == null) return;

        if (mPreferences != null) {
            switch (key) {
                case "terminal_margin_adjustment":
                    mPreferences.setTerminalMarginAdjustment(value);
                    return;
                default:
                    break;
            }
        }

        super.putBoolean(key, value);
    }

    @Override
    public boolean getBoolean(String key, boolean defValue) {
        if (key == null) return false;

        switch (key) {
            case "terminal_margin_adjustment":
                return mPreferences != null && mPreferences.isTerminalMarginAdjustmentEnabled();
            default:
                return super.getBoolean(key, defValue);
        }
    }

}
