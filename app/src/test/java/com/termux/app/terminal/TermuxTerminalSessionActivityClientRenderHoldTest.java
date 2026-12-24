package com.termux.app.terminal;

import com.termux.app.TermuxActivity;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import com.termux.terminal.TerminalSession;
import com.termux.view.TerminalView;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

@RunWith(RobolectricTestRunner.class)
public class TermuxTerminalSessionActivityClientRenderHoldTest {

    private static TermuxActivity buildActivity() throws Exception {
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        Field visible = TermuxActivity.class.getDeclaredField("mIsVisible");
        visible.setAccessible(true);
        visible.setBoolean(activity, true);
        Field preferences = TermuxActivity.class.getDeclaredField("mPreferences");
        preferences.setAccessible(true);
        preferences.set(activity, TermuxAppSharedPreferences.build(activity, true));
        return activity;
    }

    private static boolean gateDeferring(TerminalView view) throws Exception {
        Field gateField = TerminalView.class.getDeclaredField("mRenderHoldGate");
        gateField.setAccessible(true);
        Object gate = gateField.get(view);
        Method isDeferring = gate.getClass().getDeclaredMethod("isDeferring");
        isDeferring.setAccessible(true);
        return (Boolean) isDeferring.invoke(gate);
    }

    private static boolean gatePending(TerminalView view) throws Exception {
        Field gateField = TerminalView.class.getDeclaredField("mRenderHoldGate");
        gateField.setAccessible(true);
        Object gate = gateField.get(view);
        Method hasPending = gate.getClass().getDeclaredMethod("hasPendingRedraw");
        hasPending.setAccessible(true);
        return (Boolean) hasPending.invoke(gate);
    }

    @Test
    public void holdEventsRouteOnlyToCurrentSessionAndStopWakesView() throws Exception {
        TermuxActivity activity = buildActivity();
        TerminalView view = new TerminalView(activity, null);
        TerminalSession session = new TerminalSession("/system/bin/sh", "/",
            new String[0], new String[0], 10, null);
        TerminalSession other = new TerminalSession("/system/bin/sh", "/",
            new String[0], new String[0], 10, null);

        Field viewField = TermuxActivity.class.getDeclaredField("mTerminalView");
        viewField.setAccessible(true);
        viewField.set(activity, view);
        Field sessionField = TerminalView.class.getDeclaredField("mTermSession");
        sessionField.setAccessible(true);
        sessionField.set(view, session);

        TermuxTerminalSessionActivityClient client = new TermuxTerminalSessionActivityClient(activity);
        client.onRenderHoldChanged(other, true);
        Assert.assertFalse(gateDeferring(view));

        client.onRenderHoldChanged(session, true);
        Assert.assertTrue(gateDeferring(view));
        view.invalidate();
        Assert.assertTrue(gatePending(view));

        client.onRenderHoldChanged(other, false);
        Assert.assertTrue(gateDeferring(view));

        client.onPause();
        Assert.assertFalse(gateDeferring(view));

        client.onRenderHoldChanged(session, false);
        client.onRenderHoldChanged(session, true);
        Assert.assertTrue(gateDeferring(view));
        client.onStop();
        Assert.assertFalse(gateDeferring(view));
    }
}
