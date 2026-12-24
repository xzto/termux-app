package com.termux.terminal;

import android.view.KeyEvent;

import com.termux.app.terminal.io.KeyboardShortcut;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.shared.termux.terminal.TermuxTerminalSessionClientBase;
import com.termux.shared.termux.terminal.TermuxTerminalViewClientBase;
import com.termux.view.TerminalView;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class SessionShortcutRoutingTest {

    private static final KeyboardShortcut CTRL_SHIFT_T = new KeyboardShortcut('t', true,
        TermuxPropertyConstants.ACTION_SHORTCUT_CREATE_SESSION);
    private static final KeyboardShortcut CTRL_T = new KeyboardShortcut('t', false,
        TermuxPropertyConstants.ACTION_SHORTCUT_CREATE_SESSION);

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

    private static final class FakeBackend implements SessionBackend {
        final List<TerminalKeyEvent> events = new ArrayList<>();
        final boolean supportsKeys;
        final int columns;
        final int rows;
        final TerminalEmulator emulator;

        FakeBackend(boolean supportsKeys, int columns, int rows, int cellWidth, int cellHeight,
                    Integer transcriptRows, TerminalSessionClient client) {
            this.supportsKeys = supportsKeys;
            this.columns = columns;
            this.rows = rows;
            this.emulator = supportsKeys ? null
                : new TerminalEmulator(new NullOutput(), columns, rows, cellWidth, cellHeight,
                    transcriptRows, client);
        }

        @Override public void feed(byte[] bytes, int length) { }
        @Override public void resize(int columns, int rows, int cellWidth, int cellHeight) { }
        @Override public void reset() { }
        @Override public void updateTerminalSessionClient(TerminalSessionClient client) { }
        @Override public String getTitle() { return null; }
        @Override public TerminalEmulator getEmulator() { return emulator; }
        @Override public TerminalViewport getViewport() { return null; }
        @Override public SessionFrame getFrame() { return null; }
        @Override public byte[] drainReplies() { return new byte[0]; }
        @Override public void complete(int exitStatus) { }
        @Override public void close() { }
        @Override public boolean supportsKeyEncoding() { return supportsKeys; }
        @Override public byte[] encodeKey(TerminalKeyEvent event) {
            events.add(event);
            return new byte[0];
        }
    }

    private static final class ShortcutClient extends TermuxTerminalViewClientBase {
        final List<KeyboardShortcut> shortcuts;
        final List<Integer> actions = new ArrayList<>();

        ShortcutClient(List<KeyboardShortcut> shortcuts) {
            this.shortcuts = shortcuts;
        }

        @Override
        public boolean onKeyDown(int keyCode, KeyEvent event, TerminalSession session) {
            int codePoint = event.getUnicodeChar(0);
            if (codePoint <= 0) {
                if (keyCode >= KeyEvent.KEYCODE_A && keyCode <= KeyEvent.KEYCODE_Z)
                    codePoint = 'a' + (keyCode - KeyEvent.KEYCODE_A);
                else
                    codePoint = -1;
            }
            KeyboardShortcut shortcut = KeyboardShortcut.find(shortcuts, codePoint,
                event.isCtrlPressed(), event.isShiftPressed(), event.isAltPressed());
            if (shortcut == null) return false;
            if (event.getRepeatCount() == 0) actions.add(shortcut.shortcutAction);
            return true;
        }

        @Override
        public boolean onCodePoint(int codePoint, boolean ctrlDown, TerminalSession session) {
            return false;
        }
    }

    private static final class Harness {
        final TerminalView view;
        final FakeBackend backend;
        final TerminalSession session;
        final ShortcutClient client;
        final List<byte[]> writes = new ArrayList<>();

        Harness(boolean supportsKeyEncoding, List<KeyboardShortcut> shortcuts) throws Exception {
            FakeBackend[] holder = new FakeBackend[1];
            session = new TerminalSession("/system/bin/sh", "/",
                new String[]{"/system/bin/sh"}, new String[0], 10,
                new RecordingClient(), (output, columns, rows, cellWidth, cellHeight, transcriptRows, client) -> {
                    FakeBackend backend = new FakeBackend(supportsKeyEncoding, columns, rows,
                        cellWidth, cellHeight, transcriptRows, client);
                    holder[0] = backend;
                    return backend;
                });
            try {
                session.updateSize(80, 24, 8, 16);
                Assert.fail("Native spawn must fail in JVM unit tests");
            } catch (RuntimeException | Error expected) {
                // Expected before the fake backend can be used without a PTY.
            }
            backend = holder[0];
            session.mBackendClosed = false;
            session.mOutboundSink = (data, offset, count) -> {
                byte[] copy = new byte[count];
                System.arraycopy(data, offset, copy, 0, count);
                writes.add(copy);
                return ByteQueue.OfferResult.ACCEPTED;
            };
            session.mShellPid = 1234;

            client = new ShortcutClient(shortcuts);
            view = new TerminalView(RuntimeEnvironment.getApplication(), null);
            view.setTerminalViewClient(client);
            setField(view, "mTermSession", session);
            setField(view, "mEmulator", supportsKeyEncoding ? null : backend.getEmulator());
        }

        void keyDown(int keyCode, int metaState) {
            KeyEvent event = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, keyCode, 0, metaState);
            view.onKeyDown(keyCode, event);
        }
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Harness harness(boolean supportsKeyEncoding, List<KeyboardShortcut> shortcuts) throws Exception {
        return new Harness(supportsKeyEncoding, shortcuts);
    }

    @Test
    public void matchedChordIsConsumedBeforeJavaAndGhosttyKeyEncoding() throws Exception {
        for (boolean keyEncoding : new boolean[]{false, true}) {
            Harness harness = harness(keyEncoding, Collections.singletonList(CTRL_SHIFT_T));
            harness.keyDown(KeyEvent.KEYCODE_T,
                KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON
                    | KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON);

            Assert.assertEquals(keyEncoding ? "Ghostty" : "Java",
                Collections.singletonList(TermuxPropertyConstants.ACTION_SHORTCUT_CREATE_SESSION),
                harness.client.actions);
            Assert.assertTrue(keyEncoding ? "Ghostty" : "Java", harness.writes.isEmpty());
            Assert.assertTrue(keyEncoding ? "Ghostty" : "Java", harness.backend.events.isEmpty());
        }
    }

    @Test
    public void unmatchedCtrlShiftChordPassesThroughForJavaAndGhostty() throws Exception {
        for (boolean keyEncoding : new boolean[]{false, true}) {
            Harness harness = harness(keyEncoding, Collections.singletonList(CTRL_SHIFT_T));
            harness.keyDown(KeyEvent.KEYCODE_U,
                KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON
                    | KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON);

            Assert.assertTrue(keyEncoding ? "Ghostty" : "Java", harness.client.actions.isEmpty());
            if (keyEncoding) {
                Assert.assertEquals(1, harness.backend.events.size());
                Assert.assertEquals(TerminalKeyEvent.Key.U, harness.backend.events.get(0).key);
            } else {
                Assert.assertFalse("Java session should receive Ctrl+Shift+U", harness.writes.isEmpty());
            }
        }
    }

    @Test
    public void shiftedChordDoesNotMatchLegacyCtrlShortcut() throws Exception {
        for (boolean keyEncoding : new boolean[]{false, true}) {
            Harness harness = harness(keyEncoding, Collections.singletonList(CTRL_T));
            harness.keyDown(KeyEvent.KEYCODE_T,
                KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON
                    | KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON);

            Assert.assertTrue(keyEncoding ? "Ghostty" : "Java", harness.client.actions.isEmpty());
            if (keyEncoding) {
                Assert.assertEquals(1, harness.backend.events.size());
            } else {
                Assert.assertFalse("Java session should receive Ctrl+Shift+T", harness.writes.isEmpty());
            }
        }
    }

    @Test
    public void legacyCtrlChordStillMatchesWithoutShift() throws Exception {
        for (boolean keyEncoding : new boolean[]{false, true}) {
            Harness harness = harness(keyEncoding, Arrays.asList(CTRL_T));
            harness.keyDown(KeyEvent.KEYCODE_T,
                KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON);

            Assert.assertEquals(1, harness.client.actions.size());
            Assert.assertTrue(harness.backend.events.isEmpty());
            Assert.assertTrue(harness.writes.isEmpty());
        }
    }

}
