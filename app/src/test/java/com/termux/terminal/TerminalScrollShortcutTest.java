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
import java.nio.charset.StandardCharsets;

@RunWith(RobolectricTestRunner.class)
public class TerminalScrollShortcutTest {

    private static final class NullOutput extends TerminalOutput {
        @Override public void write(byte[] data, int offset, int count) { }
        @Override public void titleChanged(String oldTitle, String newTitle) { }
        @Override public void onCopyTextToClipboard(String text) { }
        @Override public void onPasteTextFromClipboard() { }
        @Override public void onBell() { }
        @Override public void onColorsChanged() { }
    }

    private static final class RecordingClient extends TermuxTerminalSessionClientBase {
        @Override public Integer getTerminalCursorStyle() {
            return TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK;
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
        TerminalEmulator emulator = new TerminalEmulator(new NullOutput(), 10, rows, 8, 16, 100,
            new RecordingClient());
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 30; i++) text.append("line ").append(i).append("\r\n");
        byte[] bytes = text.toString().getBytes(StandardCharsets.UTF_8);
        emulator.append(bytes, bytes.length);
        Assert.assertTrue("Expected scrollback history", emulator.getActiveTranscriptRows() >= rows);

        TerminalView view = new TerminalView(RuntimeEnvironment.getApplication(), null);
        view.setTerminalViewClient(new TermuxTerminalViewClientBase());
        setField(view, "mViewport", emulator);

        Assert.assertFalse("Unshifted PageUp must remain a terminal key",
            view.handleKeyCodeAction(KeyEvent.KEYCODE_PAGE_UP, 0));
        Assert.assertEquals(0, view.getTopRow());

        Assert.assertTrue("Shift+PageUp should scroll scrollback",
            view.handleKeyCodeAction(KeyEvent.KEYCODE_PAGE_UP, KeyHandler.KEYMOD_SHIFT));
        Assert.assertEquals(-rows, view.getTopRow());
        Assert.assertEquals(-rows, emulator.getTopRow());

        Assert.assertTrue("Shift+PageDown should scroll back down",
            view.handleKeyCodeAction(KeyEvent.KEYCODE_PAGE_DOWN, KeyHandler.KEYMOD_SHIFT));
        Assert.assertEquals(0, view.getTopRow());
        Assert.assertEquals(0, emulator.getTopRow());
    }

    @Test
    public void onKeyDownShiftPageKeysScrollScrollback() throws Exception {
        int rows = 5;
        TerminalEmulator emulator = new TerminalEmulator(new NullOutput(), 10, rows, 8, 16, 100,
            new RecordingClient());
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 30; i++) text.append("line ").append(i).append("\r\n");
        byte[] bytes = text.toString().getBytes(StandardCharsets.UTF_8);
        emulator.append(bytes, bytes.length);
        Assert.assertTrue("Expected scrollback history", emulator.getActiveTranscriptRows() >= rows);

        TerminalView view = new TerminalView(RuntimeEnvironment.getApplication(), null);
        view.setTerminalViewClient(new TermuxTerminalViewClientBase());
        setField(view, "mViewport", emulator);
        setField(view, "mEmulator", emulator);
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
