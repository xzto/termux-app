package com.termux.terminal;

import android.view.KeyEvent;

import com.termux.shared.termux.terminal.TermuxTerminalSessionClientBase;
import com.termux.shared.termux.terminal.TermuxTerminalViewClientBase;
import com.termux.view.TerminalView;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;

@RunWith(RobolectricTestRunner.class)
public class TerminalScrollShortcutTest {

    private static final class RecordingClient extends TermuxTerminalSessionClientBase {
        @Override public Integer getTerminalCursorStyle() {
            return TerminalConstants.CURSOR_STYLE_BLOCK;
        }
    }

    private static final class ScrollbackViewport {
        int topRow;

        TerminalViewport create(int rows, int transcriptRows) {
            return (TerminalViewport) Proxy.newProxyInstance(
                TerminalViewport.class.getClassLoader(),
                new Class<?>[]{TerminalViewport.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getRows": return rows;
                        case "getColumns": return 10;
                        case "getActiveRows": return rows + transcriptRows;
                        case "getActiveTranscriptRows": return transcriptRows;
                        case "getTopRow": return topRow;
                        case "setTopRow": topRow = (Integer) args[0]; return null;
                        case "isAlternateBufferActive": return false;
                        case "getCursorStyle": return TerminalConstants.CURSOR_STYLE_BLOCK;
                        default:
                            Class<?> returnType = method.getReturnType();
                            if (returnType == boolean.class) return false;
                            if (returnType == int.class) return 0;
                            return null;
                    }
                });
        }
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    @Test
    public void shiftPageUpAndPageDownScrollScrollbackOnlyWhenShifted() throws Exception {
        int rows = 5;
        ScrollbackViewport viewport = new ScrollbackViewport();
        TerminalView view = new TerminalView(RuntimeEnvironment.getApplication(), null);
        view.setTerminalViewClient(new TermuxTerminalViewClientBase());
        setField(view, "mViewport", viewport.create(rows, 10));

        Assert.assertFalse("Unshifted PageUp must remain a terminal key",
            view.handleKeyCodeAction(KeyEvent.KEYCODE_PAGE_UP, 0));
        Assert.assertEquals(0, view.getTopRow());

        Assert.assertTrue("Shift+PageUp should scroll scrollback",
            view.handleKeyCodeAction(KeyEvent.KEYCODE_PAGE_UP, TerminalKeyEvent.MOD_SHIFT));
        Assert.assertEquals(-rows, view.getTopRow());
        Assert.assertEquals(-rows, viewport.topRow);

        Assert.assertTrue("Shift+PageDown should scroll back down",
            view.handleKeyCodeAction(KeyEvent.KEYCODE_PAGE_DOWN, TerminalKeyEvent.MOD_SHIFT));
        Assert.assertEquals(0, view.getTopRow());
        Assert.assertEquals(0, viewport.topRow);
    }

    @Test
    public void onKeyDownShiftPageKeysScrollScrollback() throws Exception {
        int rows = 5;
        ScrollbackViewport viewport = new ScrollbackViewport();
        TerminalView view = new TerminalView(RuntimeEnvironment.getApplication(), null);
        view.setTerminalViewClient(new TermuxTerminalViewClientBase());
        setField(view, "mViewport", viewport.create(rows, 10));
        setField(view, "mTermSession", new TerminalSession("/system/bin/sh", "/",
            new String[]{"/system/bin/sh"}, new String[0], 10, new RecordingClient()));

        KeyEvent pageUp = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PAGE_UP, 0,
            KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON);
        Assert.assertTrue("Shift+PageUp should be handled onKeyDown",
            view.onKeyDown(KeyEvent.KEYCODE_PAGE_UP, pageUp));
        Assert.assertEquals(-rows, view.getTopRow());

        KeyEvent pageDown = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PAGE_DOWN, 0,
            KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON);
        Assert.assertTrue("Shift+PageDown should be handled onKeyDown",
            view.onKeyDown(KeyEvent.KEYCODE_PAGE_DOWN, pageDown));
        Assert.assertEquals(0, view.getTopRow());
    }

}
