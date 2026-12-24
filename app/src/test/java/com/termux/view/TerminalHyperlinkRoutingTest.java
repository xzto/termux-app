package com.termux.view;

import android.app.Activity;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.ViewGroup;

import com.termux.shared.termux.terminal.TermuxTerminalViewClientBase;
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
import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class TerminalHyperlinkRoutingTest {

    private static final class RecordingClient extends TermuxTerminalViewClientBase {
        String uri;
        int singleTaps;
        boolean handleHyperlink = true;
        final List<String> hovered = new ArrayList<>();
        String longPressUri;
        int hyperlinkLongPresses;
        int normalLongPresses;
        int detached; 

        @Override
        public boolean onHyperlinkClick(String uri) {
            this.uri = uri;
            return handleHyperlink;
        }

        @Override
        public boolean onHyperlinkLongPress(String uri) {
            this.longPressUri = uri;
            hyperlinkLongPresses++;
            return true;
        }

        @Override
        public boolean onHyperlinkHover(String uri) {
            hovered.add(uri);
            return true;
        }

        @Override
        public boolean onLongPress(MotionEvent event) {
            normalLongPresses++;
            return true;
        }

        @Override
        public void onSingleTapUp(MotionEvent e) {
            singleTaps++;
        }

        @Override
        public void onTerminalViewDetached() {
            detached++;
        }
    }

    private static final class Harness {
        final Activity activity;
        final TerminalView view;
        final RecordingClient client = new RecordingClient();

        Harness(String linkUri, boolean mouseTracking) throws Exception {
            this(linkUri, null, mouseTracking);
        }

        Harness(String linkUri, String secondLinkUri, boolean mouseTracking) throws Exception {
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
                        case "getTopRow": return -2;
                        case "isMouseTrackingActive": return mouseTracking;
                        case "getHyperlinkAt":
                            int column = (Integer) args[0];
                            int row = (Integer) args[1];
                            if (column == 3 && row == -1) return linkUri;
                            if (column == 4 && row == -1) return secondLinkUri;
                            return null;
                        default:
                            Class<?> returnType = method.getReturnType();
                            if (returnType == boolean.class) return false;
                            if (returnType == int.class) return 0;
                            return null;
                    }
                });
            setField(view, "mViewport", viewport);
            setField(view, "mTopRow", -2);
            view.setTextSize(12);
            Object renderer = getField(view, "mRenderer");
            Assert.assertNotNull(renderer);
            setField(renderer, "mFontWidth", 10f);
            setField(renderer, "mFontLineSpacing", 20);
            setField(renderer, "mFontLineSpacingAndAscent", 0);
            setWindowFocus(true);
        }

        void setWindowFocus(boolean focused) {
            Object viewRoot = view.getRootView().getParent();
            Assert.assertNotNull("TerminalView must be attached to a window", viewRoot);
            ShadowViewRootImpl shadow = Shadow.extract(viewRoot);
            shadow.callWindowFocusChanged(focused);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }

        void detach() {
            ViewGroup parent = (ViewGroup) view.getParent();
            Assert.assertNotNull(parent);
            parent.removeView(view);
        }

        void tap(float x, float y) throws Exception {
            MotionEvent event = MotionEvent.obtain(0, 0, MotionEvent.ACTION_UP, x, y, 0);
            invokeListener("onSingleTapUp", event);
            event.recycle();
        }

        boolean hover(int action, float x, float y) {
            MotionEvent event = MotionEvent.obtain(0, 0, action, x, y, 0);
            boolean handled = view.onHoverEvent(event);
            event.recycle();
            return handled;
        }

        void longPress(float x, float y) throws Exception {
            MotionEvent event = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, x, y, 0);
            invokeListener("onLongPress", event);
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
    public void tapOnHyperlinkCellRoutesScrolledExternalCoordinatesToClient() throws Exception {
        Harness harness = new Harness("https://example.com/link", false);
        // x=35 -> column 3, y=25 -> screen row 1, plus topRow -2 -> external row -1.
        harness.tap(35, 25);
        Assert.assertEquals("https://example.com/link", harness.client.uri);
        Assert.assertEquals(0, harness.client.singleTaps);
    }

    @Test
    public void tapWithoutHyperlinkKeepsNormalSingleTapPath() throws Exception {
        Harness harness = new Harness(null, false);
        harness.tap(35, 25);
        Assert.assertNull(harness.client.uri);
        Assert.assertEquals(1, harness.client.singleTaps);
    }

    @Test
    public void unhandledHyperlinkFallsBackToNormalSingleTap() throws Exception {
        Harness harness = new Harness("https://example.com/link", false);
        harness.client.handleHyperlink = false;
        harness.tap(35, 25);
        Assert.assertEquals("https://example.com/link", harness.client.uri);
        Assert.assertEquals(1, harness.client.singleTaps);
    }

    @Test
    public void mouseTrackingSkipsHyperlinkRouting() throws Exception {
        Harness harness = new Harness("https://example.com/link", true);
        harness.tap(35, 25);
        Assert.assertNull(harness.client.uri);
        Assert.assertEquals(1, harness.client.singleTaps);
    }

    @Test
    public void hoverTriggersOncePerHyperlinkAndResetsOnExitOrChange() throws Exception {
        Harness harness = new Harness("https://example.com/link",
            "https://example.com/other", false);
        harness.hover(MotionEvent.ACTION_HOVER_ENTER, 35, 25);
        harness.hover(MotionEvent.ACTION_HOVER_MOVE, 35, 25);
        Assert.assertEquals(1, harness.client.hovered.size());
        Assert.assertEquals("https://example.com/link", harness.client.hovered.get(0));

        harness.hover(MotionEvent.ACTION_HOVER_MOVE, 45, 25);
        Assert.assertEquals(2, harness.client.hovered.size());
        Assert.assertEquals("https://example.com/other", harness.client.hovered.get(1));
        harness.hover(MotionEvent.ACTION_HOVER_MOVE, 45, 25);
        Assert.assertEquals(2, harness.client.hovered.size());

        harness.hover(MotionEvent.ACTION_HOVER_EXIT, 45, 25);
        harness.hover(MotionEvent.ACTION_HOVER_ENTER, 35, 25);
        Assert.assertEquals(3, harness.client.hovered.size());
        Assert.assertEquals("https://example.com/link", harness.client.hovered.get(2));
    }

    @Test
    public void hoverOnlyPromptsWhileWindowFocusedAndResetsOnRefocus() throws Exception {
        Harness harness = new Harness("https://example.com/link", false);

        harness.setWindowFocus(false);
        harness.hover(MotionEvent.ACTION_HOVER_MOVE, 35, 25);
        Assert.assertEquals(0, harness.client.hovered.size());

        harness.setWindowFocus(true);
        harness.hover(MotionEvent.ACTION_HOVER_MOVE, 35, 25);
        Assert.assertEquals(1, harness.client.hovered.size());
        harness.hover(MotionEvent.ACTION_HOVER_MOVE, 35, 25);
        Assert.assertEquals(1, harness.client.hovered.size());

        harness.setWindowFocus(false);
        harness.setWindowFocus(true);
        harness.hover(MotionEvent.ACTION_HOVER_MOVE, 35, 25);
        Assert.assertEquals(2, harness.client.hovered.size());
    }

    @Test
    public void hoverPropagatesToSuperEvenWhenClientHandlesHyperlink() throws Exception {
        Harness harness = new Harness("https://example.com/link", false);
        Assert.assertFalse(harness.hover(MotionEvent.ACTION_HOVER_ENTER, 35, 25));
        Assert.assertEquals(1, harness.client.hovered.size());
    }

    @Test
    public void detachFromWindowNotifiesClientAndClearsHoverState() throws Exception {
        Harness harness = new Harness("https://example.com/link", false);
        harness.hover(MotionEvent.ACTION_HOVER_ENTER, 35, 25);
        Assert.assertEquals(1, harness.client.hovered.size());

        harness.detach();
        Assert.assertEquals(1, harness.client.detached);
        Assert.assertNull(getField(harness.view, "mHoveredHyperlink"));
    }

    @Test
    public void longPressOnHyperlinkRoutesToPromptWithoutNormalLongPress() throws Exception {
        Harness harness = new Harness("https://example.com/link", false);
        harness.longPress(35, 25);
        Assert.assertEquals("https://example.com/link", harness.client.longPressUri);
        Assert.assertEquals(1, harness.client.hyperlinkLongPresses);
        Assert.assertEquals(0, harness.client.normalLongPresses);
    }

    @Test
    public void longPressWithoutHyperlinkKeepsNormalLongPressPath() throws Exception {
        Harness harness = new Harness(null, false);
        harness.longPress(35, 25);
        Assert.assertNull(harness.client.longPressUri);
        Assert.assertEquals(0, harness.client.hyperlinkLongPresses);
        Assert.assertEquals(1, harness.client.normalLongPresses);
    }

}
