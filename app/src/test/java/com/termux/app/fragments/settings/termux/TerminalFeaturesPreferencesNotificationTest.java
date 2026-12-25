package com.termux.app.fragments.settings.termux;

import android.Manifest;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.provider.Settings;

import androidx.preference.Preference;
import androidx.preference.SwitchPreferenceCompat;

import com.termux.R;
import com.termux.app.TerminalTestProperties;
import com.termux.app.activities.SettingsActivity;
import com.termux.app.terminal.TerminalNotifications;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.terminal.TerminalNotification;
import com.termux.terminal.TerminalSession;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class TerminalFeaturesPreferencesNotificationTest {

    private static final String KEY = TermuxPropertyConstants.KEY_TERMINAL_NOTIFICATIONS;

    private TermuxAppSharedProperties mProperties;

    @Before
    public void setUp() throws Exception {
        mProperties = TerminalTestProperties.install(RuntimeEnvironment.getApplication());
        TerminalNotifications.clearAll(RuntimeEnvironment.getApplication());
        resetDataStore();
    }

    @After
    public void tearDown() throws Exception {
        TerminalNotifications.clearAll(RuntimeEnvironment.getApplication());
        TerminalTestProperties.restore();
    }

    private static void resetDataStore() throws Exception {
        java.lang.reflect.Field instance =
            TerminalFeaturesPreferencesDataStore.class.getDeclaredField("mInstance");
        instance.setAccessible(true);
        instance.set(null, null);
    }

    private static TerminalFeaturesPreferencesFragment attach(SettingsActivity activity) {
        TerminalFeaturesPreferencesFragment fragment = new TerminalFeaturesPreferencesFragment();
        activity.getSupportFragmentManager().beginTransaction()
            .replace(R.id.settings, fragment).commitNow();
        return fragment;
    }

    private static String propertiesFileContent(TermuxAppSharedProperties properties) throws Exception {
        return new String(Files.readAllBytes(properties.getPropertiesFile().toPath()), StandardCharsets.UTF_8);
    }

    @Test
    public void notificationPreferenceDefaultsFalseAndPersistsThroughPropertiesFile() throws Exception {
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        Assert.assertFalse(TerminalFeaturesPreferencesDataStore.getInstance(activity)
            .getBoolean(KEY, true));

        TerminalFeaturesPreferencesDataStore.getInstance(activity).putBoolean(KEY, true);
        Assert.assertTrue(mProperties.areTerminalNotificationsEnabled());
        Assert.assertTrue(propertiesFileContent(mProperties).contains(KEY + "=true"));

        resetDataStore();
        TerminalFeaturesPreferencesFragment fragment = attach(activity);
        Preference preference = fragment.findPreference(KEY);
        Assert.assertNotNull(preference);
        Assert.assertTrue(((SwitchPreferenceCompat) preference).isChecked());
        Assert.assertTrue(TerminalFeaturesPreferencesDataStore.getInstance(activity)
            .getBoolean(KEY, false));
        Assert.assertTrue(mProperties.areTerminalNotificationsEnabled());

        resetDataStore();
        TerminalFeaturesPreferencesFragment recreated = attach(activity);
        Preference recreatedPreference = recreated.findPreference(KEY);
        Assert.assertNotNull(recreatedPreference);
        Assert.assertTrue(((SwitchPreferenceCompat) recreatedPreference).isChecked());
        Assert.assertTrue(mProperties.areTerminalNotificationsEnabled());
    }

    @Test
    public void enablingRequestsPostNotificationsPermissionWhenDenied() {
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        Shadows.shadowOf(activity).denyPermissions(Manifest.permission.POST_NOTIFICATIONS);
        TerminalFeaturesPreferencesFragment fragment = attach(activity);
        Preference preference = fragment.findPreference(KEY);
        Assert.assertNotNull(preference);
        Assert.assertNotNull(preference.getOnPreferenceChangeListener());
        Assert.assertTrue(preference.getOnPreferenceChangeListener().onPreferenceChange(preference, true));
        org.robolectric.shadows.ShadowActivity.PermissionsRequest request =
            Shadows.shadowOf(activity).getLastRequestedPermission();
        Assert.assertNotNull(request);
        Assert.assertArrayEquals(new String[]{Manifest.permission.POST_NOTIFICATIONS},
            request.requestedPermissions);
    }

    @Test
    public void deniedPermissionResultOpensNotificationSettings() {
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        Shadows.shadowOf(activity).denyPermissions(Manifest.permission.POST_NOTIFICATIONS);
        TerminalFeaturesPreferencesFragment fragment = attach(activity);
        fragment.onRequestPermissionsResult(TerminalFeaturesPreferencesFragment.REQUEST_POST_NOTIFICATIONS,
            new String[]{Manifest.permission.POST_NOTIFICATIONS},
            new int[]{PackageManager.PERMISSION_DENIED});
        Intent started = Shadows.shadowOf(activity).getNextStartedActivity();
        Assert.assertNotNull(started);
        Assert.assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, started.getAction());
        Assert.assertEquals(activity.getPackageName(),
            started.getStringExtra(Settings.EXTRA_APP_PACKAGE));
    }

    @Test
    public void dataStoreDisableClearsPostedNotifications() throws Exception {
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        Shadows.shadowOf(activity).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        TerminalTestProperties.setProperty(mProperties, KEY, "true");
        NotificationManager manager =
            (NotificationManager) activity.getSystemService(Context.NOTIFICATION_SERVICE);
        TerminalSession session = new TerminalSession("/system/bin/sh", "/",
            new String[0], new String[0], 10, null);
        TerminalNotifications.show(activity, session,
            new TerminalNotification("n1", "", "Title", "Body", TerminalNotification.Urgency.NORMAL));
        Assert.assertEquals(1, Shadows.shadowOf(manager).getAllNotifications().size());

        TerminalFeaturesPreferencesDataStore.getInstance(activity)
            .putBoolean(KEY, false);
        Assert.assertFalse(mProperties.areTerminalNotificationsEnabled());
        Assert.assertTrue(propertiesFileContent(mProperties).contains(KEY + "=false"));
        Assert.assertFalse(TerminalFeaturesPreferencesDataStore.getInstance(activity)
            .getBoolean(KEY, true));
        Assert.assertTrue(Shadows.shadowOf(manager).getAllNotifications().isEmpty());
    }

}
