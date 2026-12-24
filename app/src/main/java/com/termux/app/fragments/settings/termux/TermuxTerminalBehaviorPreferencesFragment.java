package com.termux.app.fragments.settings.termux;

import android.content.Context;
import android.os.Bundle;

import androidx.annotation.Keep;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceManager;

import com.termux.R;

@Keep
public class TermuxTerminalBehaviorPreferencesFragment extends PreferenceFragmentCompat {

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        Context context = getContext();
        if (context == null) return;

        TermuxPropertiesDataStore dataStore = new TermuxPropertiesDataStore(context);
        PreferenceManager preferenceManager = getPreferenceManager();
        preferenceManager.setPreferenceDataStore(dataStore);

        setPreferencesFromResource(R.xml.termux_terminal_behavior_preferences, rootKey);

        TermuxPropertyPreferenceUtils.configurePreferences(this, dataStore);
    }

}
