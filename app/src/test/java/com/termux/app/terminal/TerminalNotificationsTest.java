package com.termux.app.terminal;

import android.Manifest;
import android.app.Application;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.os.Build;

import com.termux.R;
import com.termux.app.TerminalTestProperties;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.shared.termux.notification.TermuxNotificationUtils;
import com.termux.terminal.TerminalNotification;
import com.termux.terminal.TerminalSession;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowToast;

import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class TerminalNotificationsTest {

    private Application mApplication;
    private NotificationManager mManager;
    private TermuxAppSharedProperties mProperties;

    @Before
    public void setUp() throws Exception {
        mApplication = RuntimeEnvironment.getApplication();
        mProperties = TerminalTestProperties.install(mApplication);
        mManager = (NotificationManager) mApplication.getSystemService(Context.NOTIFICATION_SERVICE);
        TerminalNotifications.clearAll(mApplication);
        if (Build.VERSION.SDK_INT >= 33)
            Shadows.shadowOf(mApplication).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
    }

    @After
    public void tearDown() throws Exception {
        TerminalNotifications.clearAll(mApplication);
        TerminalTestProperties.restore();
    }

    private void setEnabled(boolean enabled) {
        TerminalTestProperties.setProperty(mProperties,
            TermuxPropertyConstants.KEY_TERMINAL_NOTIFICATIONS, String.valueOf(enabled));
    }

    private static TerminalSession session() {
        return new TerminalSession("/system/bin/sh", "/", new String[0], new String[0], 10, null);
    }

    private static TerminalNotification notification(String id, String title, String body) {
        return new TerminalNotification(id, "", title, body, TerminalNotification.Urgency.NORMAL);
    }

    private List<Notification> notifications() {
        return Shadows.shadowOf(mManager).getAllNotifications();
    }

    @Test
    public void disabledByDefaultAndRespectsOptIn() {
        Assert.assertFalse(mProperties.areTerminalNotificationsEnabled());
        TerminalSession session = session();
        TerminalNotifications.show(mApplication, session, notification("", "Title", "Body"));
        Assert.assertTrue(notifications().isEmpty());

        setEnabled(true);
        TerminalNotifications.show(mApplication, session, notification("", "Title", "Body"));
        Assert.assertEquals(1, notifications().size());
    }

    @Test
    public void lowImportanceChannelHiddenBodyAndNoActions() {
        setEnabled(true);
        TerminalSession session = session();
        TerminalNotifications.show(mApplication, session,
            notification("", "Title\r\n\u202E\u2066", "Body\u0007\u0000\u009B\nline"));

        Notification notification = notifications().get(0);
        Assert.assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility);
        Assert.assertTrue(notification.actions == null || notification.actions.length == 0);
        Assert.assertEquals("Title ", notification.extras.getString(Notification.EXTRA_TITLE));
        Assert.assertEquals("Body\nline", notification.extras.getString(Notification.EXTRA_TEXT));

        NotificationChannel channel = mManager.getNotificationChannel(TerminalNotifications.CHANNEL_ID);
        Assert.assertNotNull(channel);
        Assert.assertEquals(NotificationManager.IMPORTANCE_LOW, channel.getImportance());
        Assert.assertEquals(Notification.VISIBILITY_PRIVATE, channel.getLockscreenVisibility());
    }

    @Test
    public void occasionedNotificationsPostAndClose() {
        setEnabled(true);
        TerminalSession session = session();
        TerminalNotifications.show(mApplication, session, new TerminalNotification(
            "occ", "", "Title", "Body", TerminalNotification.Urgency.NORMAL,
            TerminalNotification.Occasion.UNFOCUSED));
        Assert.assertEquals(1, notifications().size());
        Assert.assertEquals("Body",
            notifications().get(0).extras.getString(Notification.EXTRA_TEXT));

        TerminalNotifications.show(mApplication, session, new TerminalNotification(
            "occ", "", "", "", TerminalNotification.Urgency.NORMAL,
            TerminalNotification.Occasion.INVISIBLE, true));
        Assert.assertTrue(notifications().isEmpty());
    }

    @Test
    public void replacesSameIdAndCloseAndClearCancelNotifications() {
        setEnabled(true);
        TerminalSession session = session();
        TerminalNotifications.show(mApplication, session, notification("build", "Build", "Started"));
        TerminalNotifications.show(mApplication, session, notification("build", "Build", "Finished"));
        Assert.assertEquals(1, notifications().size());
        Assert.assertEquals("Finished",
            notifications().get(0).extras.getString(Notification.EXTRA_TEXT));

        TerminalNotifications.show(mApplication, session,
            new TerminalNotification("build", "", "", "", TerminalNotification.Urgency.NORMAL, true));
        Assert.assertTrue(notifications().isEmpty());

        TerminalNotifications.show(mApplication, session, notification("other", "Other", "Body"));
        Assert.assertEquals(1, notifications().size());
        TerminalNotifications.clear(mApplication, session);
        Assert.assertTrue(notifications().isEmpty());
    }

    @Test
    public void usesBodyAsTitleWhenTitleMissingAndBoundsSlots() {
        setEnabled(true);
        TerminalSession session = session();
        TerminalNotifications.show(mApplication, session, notification("", "", "Only body"));
        Notification notification = notifications().get(0);
        Assert.assertEquals("Only body", notification.extras.getString(Notification.EXTRA_TITLE));
        String text = notification.extras.getString(Notification.EXTRA_TEXT);
        Assert.assertTrue(text == null || text.isEmpty());

        for (int i = 0; i < TerminalNotifications.MAX_SLOTS + 4; i++)
            TerminalNotifications.show(mApplication, session, notification("id" + i, "T" + i, "B"));
        Assert.assertEquals(TerminalNotifications.MAX_SLOTS, notifications().size());
    }

    @Test
    @Config(sdk = 33)
    public void deniedPostNotificationsPermissionSuppressesDeliveryWithFeedback() {
        setEnabled(true);
        Shadows.shadowOf(mApplication).denyPermissions(Manifest.permission.POST_NOTIFICATIONS);
        Assert.assertFalse(TerminalNotifications.canPost(mApplication));
        TerminalSession session = session();
        TerminalNotifications.show(mApplication, session, notification("", "Title", "Body"));
        Assert.assertTrue(notifications().isEmpty());
        Assert.assertEquals(
            mApplication.getString(R.string.termux_terminal_notifications_permission_denied_feedback),
            ShadowToast.getTextOfLatestToast());
    }

    @Test
    public void disabledPreferenceShowsFeedbackButCloseStillCancels() {
        TerminalSession session = session();
        TerminalNotifications.show(mApplication, session, notification("", "Title", "Body"));
        Assert.assertTrue(notifications().isEmpty());
        Assert.assertEquals(
            mApplication.getString(R.string.termux_terminal_notifications_disabled_feedback),
            ShadowToast.getTextOfLatestToast());

        setEnabled(true);
        TerminalNotifications.show(mApplication, session, notification("build", "Build", "Done"));
        Assert.assertEquals(1, notifications().size());
        setEnabled(false);
        TerminalNotifications.show(mApplication, session,
            new TerminalNotification("build", "", "", "", TerminalNotification.Urgency.NORMAL, true));
        Assert.assertTrue(notifications().isEmpty());
    }

    @Test
    public void disablingPreferenceClearsPostedNotifications() {
        setEnabled(true);
        TerminalSession session = session();
        TerminalNotifications.show(mApplication, session, notification("", "Title", "Body"));
        Assert.assertEquals(1, notifications().size());
        setEnabled(false);
        TerminalNotifications.onPreferenceChanged(mApplication, false);
        Assert.assertTrue(notifications().isEmpty());
    }

    @Test
    public void terminalNotificationIdsAvoidPluginAllocator() {
        TermuxAppSharedPreferences preferences = TermuxAppSharedPreferences.build(mApplication);
        Assert.assertNotNull(preferences);
        preferences.setLastNotificationId(TerminalNotifications.NOTIFICATION_ID_BASE - 1);
        int pluginId = TermuxNotificationUtils.getNextNotificationId(mApplication);
        Assert.assertEquals(TermuxConstants.TERMUX_TERMINAL_NOTIFICATION_ID_BASE +
            TerminalNotifications.MAX_SLOTS, pluginId);
        Assert.assertTrue(pluginId >= TerminalNotifications.NOTIFICATION_ID_BASE +
            TerminalNotifications.MAX_SLOTS);
    }

    @Test
    public void notificationSettingDefaultsOffAndPersistsInPropertiesFile() {
        Assert.assertFalse(mProperties.areTerminalNotificationsEnabled());
        setEnabled(true);
        Assert.assertTrue(mProperties.areTerminalNotificationsEnabled());
        setEnabled(false);
        Assert.assertFalse(mProperties.areTerminalNotificationsEnabled());
    }

}
