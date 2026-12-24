package com.termux.app.fragments.settings.termux;

import android.content.Context;
import android.os.Bundle;

import androidx.annotation.Keep;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceManager;

import com.termux.R;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;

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
