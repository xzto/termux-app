package com.termux.app.fragments.settings.termux;

import android.Manifest;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;

import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceManager;

import com.termux.R;
import com.termux.app.terminal.TerminalClipboard;
import com.termux.app.terminal.TerminalNotifications;
import com.termux.app.terminal.TerminalResizeWindow;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;

@Keep
public class TerminalFeaturesPreferencesFragment extends PreferenceFragmentCompat {

    static final int REQUEST_POST_NOTIFICATIONS = 1001;

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        Context context = getContext();
        if (context == null) return;

        TerminalFeaturesPreferencesDataStore dataStore = TerminalFeaturesPreferencesDataStore.getInstance(context);
        PreferenceManager preferenceManager = getPreferenceManager();
        preferenceManager.setPreferenceDataStore(dataStore);

        setPreferencesFromResource(R.xml.termux_terminal_features_preferences, rootKey);

        TermuxPropertyPreferenceUtils.configurePreferences(this, dataStore);
        configureNotificationPreference();
    }

    private void configureNotificationPreference() {
        Preference preference = findPreference(TermuxPropertyConstants.KEY_TERMINAL_NOTIFICATIONS);
        if (preference == null) return;
        preference.setOnPreferenceChangeListener((pref, newValue) -> {
            if (Boolean.TRUE.equals(newValue)) requestNotificationPermissionIfNeeded();
            return true;
        });
    }

    private void requestNotificationPermissionIfNeeded() {
        Context context = getContext();
        if (context == null) return;
        if (Build.VERSION.SDK_INT >= 33 &&
            !TerminalNotifications.isPostNotificationPermissionGranted(context)) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},
                REQUEST_POST_NOTIFICATIONS);
            return;
        }
        if (!TerminalNotifications.canPost(context)) {
            TerminalNotifications.showBlockedFeedback(context, true);
            TerminalNotifications.openNotificationSettings(context);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_POST_NOTIFICATIONS) return;
        Context context = getContext();
        if (context == null) return;
        if (TerminalNotifications.isPostNotificationPermissionGranted(context)) return;
        TerminalNotifications.showBlockedFeedback(context, true);
        if (!shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))
            TerminalNotifications.openNotificationSettings(context);
    }

}

class TerminalFeaturesPreferencesDataStore extends TermuxPropertiesDataStore {

    private static TerminalFeaturesPreferencesDataStore mInstance;

    private TerminalFeaturesPreferencesDataStore(Context context) {
        super(context);
    }

    public static synchronized TerminalFeaturesPreferencesDataStore getInstance(Context context) {
        if (mInstance == null) {
            mInstance = new TerminalFeaturesPreferencesDataStore(context);
        }
        return mInstance;
    }

    @Override
    public void putBoolean(String key, boolean value) {
        if (key == null) return;
        super.putBoolean(key, value);
        if (TermuxPropertyConstants.KEY_TERMINAL_NOTIFICATIONS.equals(key)) {
            TerminalNotifications.onPreferenceChanged(mContext, getBoolean(key, false));
        } else if (TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_READS.equals(key)
            || TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_WRITES.equals(key)
            || TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_WRITES_ALWAYS.equals(key)) {
            TerminalClipboard.onPreferenceChanged(mContext);
        } else if (TermuxPropertyConstants.KEY_TERMINAL_RESIZE_WINDOW.equals(key)) {
            TerminalResizeWindow.onPreferenceChanged(mContext);
        }
    }

}
