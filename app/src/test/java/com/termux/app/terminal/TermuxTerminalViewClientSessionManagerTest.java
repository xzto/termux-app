package com.termux.app.terminal;

import android.content.Context;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.drawerlayout.widget.DrawerLayout;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.terminal.io.KeyboardShortcut;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;

import java.lang.reflect.Field;
import java.util.Collections;

@RunWith(RobolectricTestRunner.class)
public class TermuxTerminalViewClientSessionManagerTest {

    private static final class Harness {
        final DrawerLayout drawer;
        final TermuxTerminalViewClient client;

        Harness(DrawerLayout drawer, TermuxTerminalViewClient client) {
            this.drawer = drawer;
            this.client = client;
        }
    }

    private static Harness createHarness() throws Exception {
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        Context context = activity;
        DrawerLayout drawer = new DrawerLayout(context);
        drawer.setId(R.id.drawer_layout);
        FrameLayout child = new FrameLayout(context);
        DrawerLayout.LayoutParams layoutParams = new DrawerLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        layoutParams.gravity = Gravity.LEFT;
        drawer.addView(child, layoutParams);
        activity.setContentView(drawer);

        Field propertiesField = TermuxActivity.class.getDeclaredField("mProperties");
        propertiesField.setAccessible(true);
        propertiesField.set(activity, TermuxAppSharedProperties.init(activity));

        TermuxTerminalViewClient client = new TermuxTerminalViewClient(activity, null);
        Field shortcutsField = TermuxTerminalViewClient.class.getDeclaredField("mSessionShortcuts");
        shortcutsField.setAccessible(true);
        shortcutsField.set(client, Collections.singletonList(new KeyboardShortcut('s', true,
            TermuxPropertyConstants.ACTION_SHORTCUT_SESSION_MANAGER)));
        return new Harness(drawer, client);
    }

    @Test
    public void sessionManagerShortcutOpensDrawer() throws Exception {
        Harness harness = createHarness();
        KeyEvent event = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_S, 0,
            KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON
                | KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON);

        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_S, event, null));
        Assert.assertTrue(harness.drawer.isDrawerOpen(Gravity.LEFT));
    }

    @Test
    public void escapeClosesOpenDrawerAndPassesThroughWhenClosed() throws Exception {
        Harness harness = createHarness();
        harness.drawer.openDrawer(Gravity.LEFT);
        Assert.assertTrue(harness.drawer.isDrawerOpen(Gravity.LEFT));

        Assert.assertTrue(harness.client.onCodePoint(27, false, null));
        Assert.assertFalse(harness.drawer.isDrawerOpen(Gravity.LEFT));

        Assert.assertFalse(harness.client.onCodePoint(27, false, null));
    }

}
