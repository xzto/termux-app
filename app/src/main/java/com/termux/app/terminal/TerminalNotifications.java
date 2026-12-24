package com.termux.app.terminal;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import android.widget.Toast;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import com.termux.shared.termux.shell.TermuxShellManager;
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.termux.terminal.TerminalNotification;
import com.termux.terminal.TerminalSession;

import java.util.ArrayList;

/** Bounded, user-visible Android notifications requested by terminal escape sequences. */
public final class TerminalNotifications {

    static final String CHANNEL_ID = "termux_terminal_notifications_channel";
    static final int NOTIFICATION_ID_BASE = TermuxConstants.TERMUX_TERMINAL_NOTIFICATION_ID_BASE;
    static final int MAX_SLOTS = TermuxConstants.TERMUX_TERMINAL_NOTIFICATION_ID_COUNT;
    private static final long BLOCKED_FEEDBACK_INTERVAL_MS = 5000L;

    // Fixed IDs and static keys bound outstanding notifications across sessions.
    private static final String[] slots = new String[MAX_SLOTS];
    private static int nextSlot;
    private static long nextEmptyKey;
    private static long lastBlockedFeedbackMs = -1L;

    private TerminalNotifications() {
    }

    public static synchronized void show(Context context, TerminalSession session, TerminalNotification notification) {
        if (context == null || session == null || notification == null) return;
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;

        String baseKey = session.mHandle + ":";
        if (notification.close) {
            if (notification.id.isEmpty()) return;
            String key = baseKey + notification.id;
            for (int i = 0; i < slots.length; i++) {
                if (key.equals(slots[i])) {
                    manager.cancel(NOTIFICATION_ID_BASE + i);
                    slots[i] = null;
                }
            }
            return;
        }
        TermuxAppSharedPreferences preferences = TermuxAppSharedPreferences.build(context);
        if (preferences == null || !preferences.areTerminalNotificationsEnabled()) {
            showBlockedFeedback(context, false);
            return;
        }
        if (!canPost(context, manager)) {
            showBlockedFeedback(context, true);
            return;
        }

        String title = notification.title.isEmpty() ? notification.body : notification.title;
        String body = notification.title.isEmpty() ? "" : notification.body;
        if (title.isEmpty() && body.isEmpty()) return;

        String key = notification.id.isEmpty()
            ? baseKey + "#" + (nextEmptyKey++)
            : baseKey + notification.id;
        int slot = -1;
        for (int i = 0; i < slots.length; i++) {
            if (key.equals(slots[i])) {
                slot = i;
                break;
            }
        }
        if (slot < 0) {
            slot = nextSlot;
            nextSlot = (nextSlot + 1) % slots.length;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                context.getString(R.string.termux_terminal_notifications_channel),
                NotificationManager.IMPORTANCE_LOW);
            channel.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
            manager.createNotificationChannel(channel);
        }
        Intent open = TermuxActivity.newInstance(context);
        int pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) pendingFlags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent contentIntent = PendingIntent.getActivity(context, 0, open, pendingFlags);
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
            ? new Notification.Builder(context, CHANNEL_ID)
            : new Notification.Builder(context);
        builder.setSmallIcon(R.drawable.ic_service_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(contentIntent);
        if (!body.isEmpty())
            builder.setStyle(new Notification.BigTextStyle().bigText(body));
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O)
            builder.setPriority(Notification.PRIORITY_LOW);

        manager.notify(NOTIFICATION_ID_BASE + slot, builder.build());
        slots[slot] = key;
    }

    /** Reapply the opt-in setting to live sessions and cancel posted notifications when disabled. */
    public static synchronized void onPreferenceChanged(Context context, boolean enabled) {
        if (context == null) return;
        TermuxShellManager shellManager = TermuxShellManager.getShellManager();
        if (shellManager != null) {
            for (TermuxSession termuxSession : new ArrayList<>(shellManager.mTermuxSessions)) {
                TerminalSession session = termuxSession.getTerminalSession();
                if (session != null) session.setNotificationsEnabled(enabled);
            }
        }
        if (!enabled) clearAll(context);
    }

    public static synchronized void clear(Context context, TerminalSession session) {
        if (context == null || session == null) return;
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;
        String prefix = session.mHandle + ":";
        for (int i = 0; i < slots.length; i++) {
            if (slots[i] != null && slots[i].startsWith(prefix)) {
                manager.cancel(NOTIFICATION_ID_BASE + i);
                slots[i] = null;
            }
        }
    }

    public static synchronized void clearAll(Context context) {
        if (context == null) return;
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;
        for (int i = 0; i < slots.length; i++) {
            manager.cancel(NOTIFICATION_ID_BASE + i);
            slots[i] = null;
        }
        nextSlot = 0;
        nextEmptyKey = 0;
        lastBlockedFeedbackMs = -1L;
    }

    public static boolean isPostNotificationPermissionGranted(Context context) {
        return context != null && (Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED);
    }

    static boolean canPost(Context context, NotificationManager manager) {
        if (context == null || manager == null) return false;
        if (!isPostNotificationPermissionGranted(context)) return false;
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.N || manager.areNotificationsEnabled();
    }

    public static boolean canPost(Context context) {
        if (context == null) return false;
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        return canPost(context, manager);
    }

    public static synchronized void showBlockedFeedback(Context context, boolean permissionDenied) {
        if (context == null) return;
        long now = SystemClock.elapsedRealtime();
        if (lastBlockedFeedbackMs >= 0 && now >= lastBlockedFeedbackMs &&
            now - lastBlockedFeedbackMs < BLOCKED_FEEDBACK_INTERVAL_MS)
            return;
        lastBlockedFeedbackMs = now;
        int message = permissionDenied
            ? R.string.termux_terminal_notifications_permission_denied_feedback
            : R.string.termux_terminal_notifications_disabled_feedback;
        Toast.makeText(context, context.getString(message), Toast.LENGTH_SHORT).show();
    }

    public static void openNotificationSettings(Context context) {
        if (context == null) return;
        Intent intent;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.getPackageName());
        } else {
            intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + context.getPackageName()));
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
    }

}
