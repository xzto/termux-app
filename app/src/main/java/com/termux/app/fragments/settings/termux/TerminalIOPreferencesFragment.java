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
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;

@Keep
public class TerminalIOPreferencesFragment extends PreferenceFragmentCompat {

    static final int REQUEST_POST_NOTIFICATIONS = 1001;

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        Context context = getContext();
        if (context == null) return;

        TerminalIOPreferencesDataStore dataStore = TerminalIOPreferencesDataStore.getInstance(context);
        PreferenceManager preferenceManager = getPreferenceManager();
        preferenceManager.setPreferenceDataStore(dataStore);

        setPreferencesFromResource(R.xml.termux_terminal_io_preferences, rootKey);

        configureNotificationPreference();
        TermuxPropertyPreferenceUtils.configurePreferences(this, dataStore);
    }

    private void configureNotificationPreference() {
        Preference preference = findPreference("terminal_notifications");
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
                case "terminal_notifications":
                    mPreferences.setTerminalNotificationsEnabled(value);
                    TerminalNotifications.onPreferenceChanged(mContext, value);
                    return;
                case "terminal_clipboard_reads":
                    mPreferences.setTerminalClipboardReadsEnabled(value);
                    TerminalClipboard.onPreferenceChanged(mContext);
                    return;
                case "terminal_clipboard_writes":
                    mPreferences.setTerminalClipboardWritesEnabled(value);
                    TerminalClipboard.onPreferenceChanged(mContext);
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
            case "terminal_notifications":
                return mPreferences != null && mPreferences.areTerminalNotificationsEnabled();
            case "terminal_clipboard_reads":
                return mPreferences != null && mPreferences.areTerminalClipboardReadsEnabled();
            case "terminal_clipboard_writes":
                return mPreferences != null && mPreferences.areTerminalClipboardWritesEnabled();
            default:
                return super.getBoolean(key, defValue);
        }
    }

}
