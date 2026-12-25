package com.termux.app.terminal;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.os.Build;

import com.termux.app.TerminalTestProperties;
import com.termux.app.TermuxActivity;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.terminal.TerminalNotification;
import com.termux.terminal.TerminalSession;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.RuntimeEnvironment;

@RunWith(RobolectricTestRunner.class)
public class TermuxTerminalSessionActivityClientNotificationTest {

    @Test
    public void delegatesNotificationDeliveryAndClear() throws Exception {
        TermuxAppSharedProperties properties =
            TerminalTestProperties.install(RuntimeEnvironment.getApplication());
        try {
            TerminalTestProperties.setProperty(properties,
                TermuxPropertyConstants.KEY_TERMINAL_NOTIFICATIONS, "true");
            TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
            if (Build.VERSION.SDK_INT >= 33)
                Shadows.shadowOf(RuntimeEnvironment.getApplication())
                    .grantPermissions(Manifest.permission.POST_NOTIFICATIONS);

            NotificationManager manager = (NotificationManager) activity.getSystemService(Context.NOTIFICATION_SERVICE);
            TerminalNotifications.clearAll(activity);
            TermuxTerminalSessionActivityClient client = new TermuxTerminalSessionActivityClient(activity);
            TerminalSession session = new TerminalSession("/system/bin/sh", "/",
                new String[0], new String[0], 10, null);

            Assert.assertFalse(client.isSessionVisible(session));
            Assert.assertFalse(client.isSessionFocused(session));

            client.onNotification(session,
                new TerminalNotification("n1", "", "Title", "Body", TerminalNotification.Urgency.NORMAL));
            Assert.assertEquals(1, Shadows.shadowOf(manager).getAllNotifications().size());
            Notification posted = Shadows.shadowOf(manager).getAllNotifications().get(0);
            Assert.assertEquals("Title", posted.extras.getString(Notification.EXTRA_TITLE));
            Assert.assertEquals("Body", posted.extras.getString(Notification.EXTRA_TEXT));

            client.onNotificationsCleared(session);
            Assert.assertTrue(Shadows.shadowOf(manager).getAllNotifications().isEmpty());
            TerminalNotifications.clearAll(activity);
        } finally {
            TerminalTestProperties.restore();
        }
    }

}
