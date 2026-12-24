package com.termux.app.fragments.settings.termux;

import android.content.Context;
import android.os.Bundle;

import androidx.annotation.Keep;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceManager;

import com.termux.R;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;

@Keep
public class TerminalIOPreferencesFragment extends PreferenceFragmentCompat {

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        Context context = getContext();
        if (context == null) return;

        TerminalIOPreferencesDataStore dataStore = TerminalIOPreferencesDataStore.getInstance(context);
        PreferenceManager preferenceManager = getPreferenceManager();
        preferenceManager.setPreferenceDataStore(dataStore);

        setPreferencesFromResource(R.xml.termux_terminal_io_preferences, rootKey);

        TermuxPropertyPreferenceUtils.configurePreferences(this, dataStore);
    }

}

class TerminalIOPreferencesDataStore extends TermuxPropertiesDataStore {

    private final TermuxAppSharedPreferences mPreferences;

    private static TerminalIOPreferencesDataStore mInstance;

    private TerminalIOPreferencesDataStore(Context context) {
        super(context);
        mPreferences = TermuxAppSharedPreferences.build(context, true);
    }

    public static synchronized TerminalIOPreferencesDataStore getInstance(Context context) {
        if (mInstance == null) {
            mInstance = new TerminalIOPreferencesDataStore(context);
        }
        return mInstance;
    }



    @Override
    public void putBoolean(String key, boolean value) {
        if (key == null) return;

        if (mPreferences != null) {
            switch (key) {
                case "soft_keyboard_enabled":
                    mPreferences.setSoftKeyboardEnabled(value);
                    return;
                case "soft_keyboard_enabled_only_if_no_hardware":
                    mPreferences.setSoftKeyboardEnabledOnlyIfNoHardware(value);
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
            case "soft_keyboard_enabled":
                return mPreferences != null && mPreferences.isSoftKeyboardEnabled();
            case "soft_keyboard_enabled_only_if_no_hardware":
                return mPreferences != null && mPreferences.isSoftKeyboardEnabledOnlyIfNoHardware();
            default:
                return super.getBoolean(key, defValue);
        }
    }

}
