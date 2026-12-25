package com.termux.view;

import android.app.Activity;
import android.os.Looper;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.PointerIcon;

import com.termux.shared.termux.terminal.TermuxTerminalViewClientBase;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;
import com.termux.terminal.TerminalViewport;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowViewRootImpl;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class TerminalMouseTrackingRoutingTest {

    private static final class RecordingClient extends TermuxTerminalViewClientBase {
        int singleTaps;
        int pasteCalls;
        TerminalSession pastedSession;

        @Override
        public void onSingleTapUp(MotionEvent e) {
            singleTaps++;
        }

        @Override
        public void onPasteFromClipboard(TerminalSession session) {
            pasteCalls++;
            pastedSession = session;
        }
    }

    private static final class Harness {
        final Activity activity;
        final TerminalView view;
        final RecordingClient client = new RecordingClient();
        final List<String> mouseEvents = new ArrayList<>();
        int topRow = 0;
        boolean shiftCapture = true;
        int pointerShape = TerminalViewport.POINTER_SHAPE_DEFAULT;

        Harness(boolean mouseTracking) throws Exception {
            ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class)
                .create().start().resume();
            activity = controller.get();
            view = new TerminalView(activity, null);
            view.setTerminalViewClient(client);
            activity.setContentView(view);
            controller.visible();

            TerminalViewport viewport = (TerminalViewport) Proxy.newProxyInstance(
                TerminalViewport.class.getClassLoader(),
                new Class<?>[]{TerminalViewport.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getColumns": return 10;
                        case "getRows": return 4;
                        case "getActiveTranscriptRows": return 5;
                        case "getActiveRows": return 9;
                        case "getTopRow": return topRow;
                        case "setTopRow":
                            topRow = (Integer) args[0];
                            return null;
                        case "isMouseTrackingActive": return mouseTracking;
                        case "isMouseShiftCaptureEnabled": return shiftCapture;
                        case "getPointerShape": return pointerShape;
                        case "getHyperlinkAt": return "https://example.com/link";
                        case "sendMouseEvent":
                            if (args.length == 5) {
                                mouseEvents.add(args[0] + ":" + args[1] + ":" + args[2] + ":"
                                    + args[3] + ":" + args[4]);
                            } else {
                                mouseEvents.add(args[0] + ":" + args[1] + ":" + args[2] + ":"
                                    + args[3] + ":4arg");
                            }
                            return null;
                        default:
                            Class<?> returnType = method.getReturnType();
                            if (returnType == boolean.class) return false;
                            if (returnType == int.class) return 0;
                            return null;
                    }
                });
            setField(view, "mViewport", viewport);
            setField(view, "mTopRow", 0);
            view.setTextSize(12);
            Object renderer = getField(view, "mRenderer");
            Assert.assertNotNull(renderer);
            setField(renderer, "mFontWidth", 10f);
            setField(renderer, "mFontLineSpacing", 20);
            setField(renderer, "mFontLineSpacingAndAscent", 0);

            Object viewRoot = view.getRootView().getParent();
            ShadowViewRootImpl shadow = Shadow.extract(viewRoot);
            shadow.callWindowFocusChanged(true);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }

        MotionEvent mouse(int action, float x, float y, int metaState) {
            MotionEvent event = MotionEvent.obtain(0, 0, action, x, y, metaState);
            event.setSource(InputDevice.SOURCE_MOUSE);
            return event;
        }

        MotionEvent mouseButton(int action, float x, float y, int buttonState, int metaState) {
            MotionEvent.PointerProperties[] properties = {new MotionEvent.PointerProperties()};
            properties[0].id = 0;
            properties[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;
            MotionEvent.PointerCoords[] coords = {new MotionEvent.PointerCoords()};
            coords[0].x = x;
            coords[0].y = y;
            return MotionEvent.obtain(0, 0, action, 1, properties, coords, metaState, buttonState,
                1.0f, 1.0f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        }

        void hover(int action, float x, float y) {
            hover(action, x, y, 0, 0);
        }

        void hover(int action, float x, float y, int metaState, int source) {
            MotionEvent event = MotionEvent.obtain(0, 0, action, x, y, metaState);
            if (source != 0) event.setSource(source);
            view.onHoverEvent(event);
            event.recycle();
        }

        void touchUp(float x, float y) throws Exception {
            MotionEvent event = MotionEvent.obtain(0, 0, MotionEvent.ACTION_UP, x, y, 0);
            event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            invokeListener("onUp", event);
            event.recycle();
        }

        void scrollMouse(float x, float y, boolean up) {
            scrollMouse(x, y, up, 0);
        }

        void scrollMouse(float x, float y, boolean up, int metaState) {
            MotionEvent event = mouse(MotionEvent.ACTION_SCROLL, x, y, metaState);
            view.doScroll(event, up ? -3 : 3);
            event.recycle();
        }

        private void invokeListener(String methodName, MotionEvent event) throws Exception {
            Object recognizer = getField(view, "mGestureRecognizer");
            Object listener = getField(recognizer, "mListener");
            Method method = listener.getClass().getDeclaredMethod(methodName, MotionEvent.class);
            method.setAccessible(true);
            method.invoke(listener, event);
        }
    }

    private static Object getField(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    @Test
    public void touchTapWithMouseTrackingSendsPressAndReleaseAtCell() throws Exception {
        Harness harness = new Harness(true);
        harness.touchUp(35, 25);
        Assert.assertEquals(Arrays.asList("0:4:2:true:0", "0:4:2:false:0"),
            harness.mouseEvents);
        Assert.assertEquals(0, harness.client.singleTaps);
    }

    @Test
    public void touchTapWithoutMouseTrackingDoesNotSendReports() throws Exception {
        Harness harness = new Harness(false);
        harness.touchUp(35, 25);
        Assert.assertTrue(harness.mouseEvents.isEmpty());
    }

    @Test
    public void mouseButtonsMotionsAndModifiersReachViewport() throws Exception {
        Harness harness = new Harness(true);
        int mods = KeyEvent.META_SHIFT_ON | KeyEvent.META_CTRL_ON;

        MotionEvent down = harness.mouse(MotionEvent.ACTION_DOWN, 35, 25, mods);
        harness.view.onTouchEvent(down);
        down.recycle();
        MotionEvent move = harness.mouse(MotionEvent.ACTION_MOVE, 45, 25, 0);
        harness.view.onTouchEvent(move);
        move.recycle();
        MotionEvent up = harness.mouse(MotionEvent.ACTION_UP, 35, 25, 0);
        harness.view.onTouchEvent(up);
        up.recycle();

        // Shift=1, ctrl=2 in the TerminalKeyEvent modifier layout; moved uses code 32.
        Assert.assertEquals(Arrays.asList(
            "0:4:2:true:3",
            "32:5:2:true:0",
            "0:4:2:false:0"
        ), harness.mouseEvents);
    }

    @Test
    public void middleClickRoutesClipboardPasteThroughClient() throws Exception {
        Harness harness = new Harness(false);
        TerminalSession session = new TerminalSession("/system/bin/sh", "/",
            new String[0], new String[0], 10,
            (TerminalSessionClient) Proxy.newProxyInstance(
                TerminalSessionClient.class.getClassLoader(),
                new Class<?>[]{TerminalSessionClient.class},
                (proxy, method, args) -> {
                    if (method.getReturnType() == boolean.class) return false;
                    if (method.getReturnType() == int.class) return 0;
                    return null;
                }));
        harness.view.mTermSession = session;

        MotionEvent middleDown = harness.mouseButton(
            MotionEvent.ACTION_DOWN, 35, 25, MotionEvent.BUTTON_TERTIARY, 0);
        harness.view.onTouchEvent(middleDown);
        middleDown.recycle();

        Assert.assertEquals(1, harness.client.pasteCalls);
        Assert.assertSame(session, harness.client.pastedSession);
    }

    @Test
    public void rightAndMiddleButtonsAndMotionRouteWhileTracking() throws Exception {
        Harness harness = new Harness(true);

        MotionEvent rightDown = harness.mouseButton(
            MotionEvent.ACTION_DOWN, 35, 25, MotionEvent.BUTTON_SECONDARY, 0);
        harness.view.onTouchEvent(rightDown);
        rightDown.recycle();
        MotionEvent rightMove = harness.mouseButton(
            MotionEvent.ACTION_MOVE, 45, 25, MotionEvent.BUTTON_SECONDARY, 0);
        harness.view.onTouchEvent(rightMove);
        rightMove.recycle();
        MotionEvent rightUp = harness.mouseButton(MotionEvent.ACTION_UP, 35, 25, 0, 0);
        harness.view.onTouchEvent(rightUp);
        rightUp.recycle();

        MotionEvent middleDown = harness.mouseButton(
            MotionEvent.ACTION_DOWN, 35, 25, MotionEvent.BUTTON_TERTIARY, 0);
        harness.view.onTouchEvent(middleDown);
        middleDown.recycle();
        MotionEvent middleUp = harness.mouseButton(MotionEvent.ACTION_UP, 35, 25, 0, 0);
        harness.view.onTouchEvent(middleUp);
        middleUp.recycle();

        Assert.assertEquals(Arrays.asList(
            "2:4:2:true:0",
            "34:5:2:true:0",
            "2:4:2:false:0",
            "1:4:2:true:0",
            "1:4:2:false:0"
        ), harness.mouseEvents);
    }

    @Test
    public void hoverReportsButtonlessMotionOnlyWhileTracking() throws Exception {
        Harness tracking = new Harness(true);
        tracking.hover(MotionEvent.ACTION_HOVER_ENTER, 35, 25);
        tracking.hover(MotionEvent.ACTION_HOVER_MOVE, 45, 25);
        Assert.assertEquals(Arrays.asList("35:4:2:true:0", "35:5:2:true:0"),
            tracking.mouseEvents);

        Harness idle = new Harness(false);
        idle.hover(MotionEvent.ACTION_HOVER_ENTER, 35, 25);
        idle.hover(MotionEvent.ACTION_HOVER_MOVE, 45, 25);
        Assert.assertTrue(idle.mouseEvents.isEmpty());
        Assert.assertEquals(0, idle.client.singleTaps);
    }

    @Test
    public void mouseWheelReportsWhileTrackingAndScrollsOtherwise() throws Exception {
        Harness tracking = new Harness(true);
        tracking.scrollMouse(35, 25, true);
        Assert.assertEquals(Arrays.asList(
            "64:4:2:true:0",
            "64:4:2:true:0",
            "64:4:2:true:0"
        ), tracking.mouseEvents);
        Assert.assertEquals(0, tracking.topRow);

        Harness scrolling = new Harness(false);
        scrolling.scrollMouse(35, 25, true);
        Assert.assertTrue(scrolling.mouseEvents.isEmpty());
        Assert.assertEquals(-3, scrolling.topRow);
    }

    @Test
    public void shiftBypassesMouseTrackingUnlessXtshiftescapeCapturesIt() throws Exception {
        int shift = KeyEvent.META_SHIFT_ON;
        Harness bypassed = new Harness(true);
        bypassed.shiftCapture = false;

        MotionEvent down = bypassed.mouse(MotionEvent.ACTION_DOWN, 35, 25, shift);
        bypassed.view.onTouchEvent(down);
        down.recycle();
        MotionEvent move = bypassed.mouse(MotionEvent.ACTION_MOVE, 45, 25, shift);
        bypassed.view.onTouchEvent(move);
        move.recycle();
        MotionEvent up = bypassed.mouse(MotionEvent.ACTION_UP, 35, 25, shift);
        bypassed.view.onTouchEvent(up);
        up.recycle();
        Assert.assertTrue(bypassed.mouseEvents.isEmpty());

        bypassed.hover(MotionEvent.ACTION_HOVER_ENTER, 35, 25, shift, InputDevice.SOURCE_MOUSE);
        bypassed.hover(MotionEvent.ACTION_HOVER_MOVE, 45, 25, shift, InputDevice.SOURCE_MOUSE);
        Assert.assertTrue(bypassed.mouseEvents.isEmpty());

        bypassed.scrollMouse(35, 25, true, shift);
        Assert.assertTrue(bypassed.mouseEvents.isEmpty());
        Assert.assertEquals(-3, bypassed.topRow);

        // Without Shift, tracking still receives the same events.
        bypassed.hover(MotionEvent.ACTION_HOVER_MOVE, 45, 25, 0, InputDevice.SOURCE_MOUSE);
        Assert.assertEquals(Arrays.asList("35:5:2:true:0"), bypassed.mouseEvents);

        Harness captured = new Harness(true);
        captured.shiftCapture = true;
        MotionEvent capturedDown = captured.mouse(MotionEvent.ACTION_DOWN, 35, 25, shift);
        captured.view.onTouchEvent(capturedDown);
        capturedDown.recycle();
        MotionEvent capturedUp = captured.mouse(MotionEvent.ACTION_UP, 35, 25, shift);
        captured.view.onTouchEvent(capturedUp);
        capturedUp.recycle();
        captured.hover(MotionEvent.ACTION_HOVER_MOVE, 45, 25, shift, InputDevice.SOURCE_MOUSE);
        captured.scrollMouse(35, 25, true, shift);
        Assert.assertEquals(Arrays.asList(
            "0:4:2:true:1",
            "0:4:2:false:1",
            "35:5:2:true:1",
            "64:4:2:true:1",
            "64:4:2:true:1",
            "64:4:2:true:1"
        ), captured.mouseEvents);
    }

    @Test
    public void shiftBypassMidDragReleasesCapturedButtonWithoutStaleRelease() throws Exception {
        int shift = KeyEvent.META_SHIFT_ON;
        Harness harness = new Harness(true);
        harness.shiftCapture = false;

        MotionEvent down = harness.mouseButton(
            MotionEvent.ACTION_DOWN, 35, 25, MotionEvent.BUTTON_SECONDARY, 0);
        harness.view.onTouchEvent(down);
        down.recycle();
        MotionEvent bypassedMove = harness.mouse(MotionEvent.ACTION_MOVE, 45, 25, shift);
        harness.view.onTouchEvent(bypassedMove);
        bypassedMove.recycle();
        MotionEvent up = harness.mouse(MotionEvent.ACTION_UP, 45, 25, 0);
        harness.view.onTouchEvent(up);
        up.recycle();

        Assert.assertEquals(Arrays.asList(
            "2:4:2:true:0",
            "2:5:2:false:1"
        ), harness.mouseEvents);
    }

    @Test
    public void pointerShapeMapsToSystemPointerIcon() throws Exception {
        Assert.assertEquals(PointerIcon.TYPE_HAND,
            TerminalView.pointerIconType(TerminalViewport.POINTER_SHAPE_POINTER));
        Assert.assertEquals(PointerIcon.TYPE_TEXT,
            TerminalView.pointerIconType(TerminalViewport.POINTER_SHAPE_TEXT));
        Assert.assertEquals(PointerIcon.TYPE_DEFAULT,
            TerminalView.pointerIconType(TerminalViewport.POINTER_SHAPE_PROGRESS));
        Assert.assertEquals(PointerIcon.TYPE_DEFAULT, TerminalView.pointerIconType(999));

        Harness harness = new Harness(false);
        harness.pointerShape = TerminalViewport.POINTER_SHAPE_POINTER;
        harness.hover(MotionEvent.ACTION_HOVER_ENTER, 35, 25, 0, InputDevice.SOURCE_MOUSE);
        PointerIcon icon = harness.view.getPointerIcon();
        Assert.assertNotNull(icon);
        Assert.assertEquals(PointerIcon.TYPE_HAND, pointerIconType(icon));

        harness.pointerShape = TerminalViewport.POINTER_SHAPE_CROSSHAIR;
        harness.hover(MotionEvent.ACTION_HOVER_MOVE, 35, 25, 0, InputDevice.SOURCE_STYLUS);
        Assert.assertEquals(PointerIcon.TYPE_CROSSHAIR, pointerIconType(harness.view.getPointerIcon()));

        harness.pointerShape = TerminalViewport.POINTER_SHAPE_DEFAULT;
        harness.hover(MotionEvent.ACTION_HOVER_MOVE, 35, 25, 0, InputDevice.SOURCE_MOUSE);
        Assert.assertEquals(PointerIcon.TYPE_DEFAULT, pointerIconType(harness.view.getPointerIcon()));
    }

    private static int pointerIconType(PointerIcon icon) throws Exception {
        Assert.assertNotNull(icon);
        Method method = PointerIcon.class.getMethod("getType");
        return (Integer) method.invoke(icon);
    }
}
