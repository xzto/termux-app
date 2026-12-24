package com.termux.view;

import android.app.Activity;
import android.graphics.Canvas;
import android.os.Looper;

import com.termux.terminal.TerminalColors;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalViewport;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@RunWith(RobolectricTestRunner.class)
public class TerminalViewRenderHoldTest {

    private static final long MAX_HOLD_MS = 500L;

    private static final class Harness {
        final TerminalView view;
        final AtomicInteger rowsRead = new AtomicInteger();

        Harness() throws Exception {
            ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class)
                .create().start().resume();
            Activity activity = controller.get();
            view = new TerminalView(activity, null);
            view.setTerminalViewClient((TerminalViewClient) Proxy.newProxyInstance(
                TerminalViewClient.class.getClassLoader(),
                new Class<?>[]{TerminalViewClient.class},
                (proxy, method, args) -> {
                    Class<?> returnType = method.getReturnType();
                    if (returnType == boolean.class) return false;
                    if (returnType == int.class) return 0;
                    if (returnType == float.class) return 0f;
                    return null;
                }));
            activity.setContentView(view);
            controller.visible();
            view.setTextSize(12);
            setField(view.mRenderer, "mFontWidth", 8f);
            setField(view.mRenderer, "mFontLineSpacing", 16);
            setField(view.mRenderer, "mFontLineSpacingAndAscent", 0);
            TerminalColors colors = new TerminalColors();
            TerminalViewport viewport = (TerminalViewport) Proxy.newProxyInstance(
                TerminalViewport.class.getClassLoader(),
                new Class<?>[]{TerminalViewport.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getColumns": return 4;
                        case "getRows": return 2;
                        case "getActiveRows": return 2;
                        case "getTopRow": return 0;
                        case "getRow":
                            rowsRead.incrementAndGet();
                            return null;
                        case "getColors": return colors;
                        case "getCursorStyle": return TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK;
                        default:
                            Class<?> returnType = method.getReturnType();
                            if (returnType == boolean.class) return false;
                            if (returnType == int.class) return 0;
                            return null;
                    }
                });
            setField(view, "mViewport", viewport);
        }

        boolean invalidated() {
            return Shadows.shadowOf(view).wasInvalidated();
        }

        void clearInvalidated() {
            Shadows.shadowOf(view).clearWasInvalidated();
        }

        void draw() {
            view.onDraw(new Canvas());
        }
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    @Test
    public void holdCoalescesRedrawsAndReleaseDrawsFinalFrame() throws Exception {
        Harness harness = new Harness();
        harness.view.onRenderHoldChanged(true);
        harness.clearInvalidated();

        harness.view.invalidate();
        harness.view.invalidate();
        Assert.assertFalse(harness.invalidated());
        harness.draw();
        Assert.assertEquals(0, harness.rowsRead.get());

        harness.clearInvalidated();
        harness.view.onRenderHoldChanged(false);
        Assert.assertTrue(harness.invalidated());
        harness.draw();
        Assert.assertTrue(harness.rowsRead.get() > 0);

        harness.clearInvalidated();
        harness.view.invalidate();
        Assert.assertTrue(harness.invalidated());
    }

    @Test
    public void backgroundWakeReleasesHeldView() throws Exception {
        Harness harness = new Harness();
        harness.view.onRenderHoldChanged(true);
        harness.clearInvalidated();
        harness.view.invalidate();
        Assert.assertFalse(harness.invalidated());
        harness.draw();
        Assert.assertEquals(0, harness.rowsRead.get());

        harness.clearInvalidated();
        harness.view.wakeRenderHold();
        Assert.assertTrue(harness.invalidated());
        harness.draw();
        Assert.assertTrue(harness.rowsRead.get() > 0);

        harness.clearInvalidated();
        harness.view.invalidate();
        Assert.assertTrue(harness.invalidated());
    }

    @Test
    public void timeoutWakesHeldViewAndNextHoldRearms() throws Exception {
        Harness harness = new Harness();
        harness.view.onRenderHoldChanged(true);
        harness.clearInvalidated();
        harness.view.invalidate();
        Assert.assertFalse(harness.invalidated());

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(MAX_HOLD_MS, TimeUnit.MILLISECONDS);
        Assert.assertTrue(harness.invalidated());
        harness.draw();
        Assert.assertTrue(harness.rowsRead.get() > 0);

        harness.clearInvalidated();
        harness.view.invalidate();
        Assert.assertTrue(harness.invalidated());

        harness.view.onRenderHoldChanged(false);
        harness.view.onRenderHoldChanged(true);
        harness.clearInvalidated();
        harness.view.invalidate();
        Assert.assertFalse(harness.invalidated());
    }
}
