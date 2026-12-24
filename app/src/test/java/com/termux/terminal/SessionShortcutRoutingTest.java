package com.termux.terminal;

import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.ArrayAdapter;
import android.widget.FrameLayout;
import android.widget.ListView;

import androidx.drawerlayout.widget.DrawerLayout;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.shared.termux.extrakeys.ExtraKeyButton;
import com.termux.shared.termux.extrakeys.ExtraKeysConstants;
import com.termux.shared.termux.terminal.io.TerminalExtraKeys;
import com.termux.app.terminal.TermuxTerminalSessionActivityClient;
import com.termux.app.terminal.TermuxTerminalViewClient;
import com.termux.app.terminal.io.KeyboardShortcut;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.shared.termux.terminal.TermuxTerminalSessionClientBase;
import com.termux.shared.termux.terminal.TermuxTerminalViewClientBase;
import com.termux.view.TerminalView;

import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.shadows.ShadowAlertDialog;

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

        void keyUp(int keyCode, int metaState) {
            KeyEvent event = new KeyEvent(0, 0, KeyEvent.ACTION_UP, keyCode, 0, metaState);
            view.onKeyUp(keyCode, event);
        }
    }

    private static final class RecordingActivityClient extends TermuxTerminalSessionActivityClient {
        final List<Integer> switched = new ArrayList<>();
        final List<TerminalSession> closed = new ArrayList<>();

        RecordingActivityClient(TermuxActivity activity) {
            super(activity);
        }

        @Override
        public void switchToSession(int index) {
            switched.add(index);
        }

        @Override
        public void closeSession(TerminalSession session) {
            closed.add(session);
        }
    }

    private static final class ActualClient {
        final TermuxTerminalViewClient viewClient;
        final RecordingActivityClient sessionClient;
        final TermuxActivity activity;

        ActualClient(TermuxTerminalViewClient viewClient, RecordingActivityClient sessionClient,
                TermuxActivity activity) {
            this.viewClient = viewClient;
            this.sessionClient = sessionClient;
            this.activity = activity;
        }
    }

    private static List<KeyboardShortcut> defaultSessionShortcuts() {
        List<KeyboardShortcut> shortcuts = new ArrayList<>();
        for (int digit = 1; digit <= 9; digit++) {
            shortcuts.add(new KeyboardShortcut('0' + digit, true,
                TermuxPropertyConstants.ACTION_SHORTCUT_SELECT_SESSION_1 + digit - 1));
        }
        shortcuts.add(new KeyboardShortcut('0', true,
            TermuxPropertyConstants.ACTION_SHORTCUT_SELECT_SESSION_10));
        shortcuts.add(new KeyboardShortcut('q', true, TermuxPropertyConstants.ACTION_SHORTCUT_KILL_SESSION));
        shortcuts.add(new KeyboardShortcut('t', true, TermuxPropertyConstants.ACTION_SHORTCUT_CREATE_SESSION));
        return shortcuts;
    }

    private static ActualClient useActualClient(Harness harness) throws Exception {
        return useActualClient(harness, false, defaultSessionShortcuts());
    }

    private static ActualClient useActualClient(Harness harness, boolean readAlt) throws Exception {
        return useActualClient(harness, readAlt, defaultSessionShortcuts());
    }

    private static ActualClient useActualClient(Harness harness, boolean readAlt,
                                                List<KeyboardShortcut> shortcuts) throws Exception {
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        setField(activity, "mProperties", TermuxAppSharedProperties.init(activity));
        setField(activity, "mTerminalView", harness.view);
        RecordingActivityClient sessionClient = new RecordingActivityClient(activity);
        TermuxTerminalViewClient viewClient = readAlt
            ? new TermuxTerminalViewClient(activity, sessionClient) {
                @Override
                public boolean readAltKey() {
                    return true;
                }
            }
            : new TermuxTerminalViewClient(activity, sessionClient);
        setField(viewClient, "mSessionShortcuts", shortcuts);
        harness.view.setTerminalViewClient(viewClient);
        return new ActualClient(viewClient, sessionClient, activity);
    }

    private static DrawerLayout attachOpenDrawer(TermuxActivity activity, int sessionCount) {
        DrawerLayout drawer = new DrawerLayout(activity);
        drawer.setId(R.id.drawer_layout);
        ListView listView = new ListView(activity);
        listView.setId(R.id.terminal_sessions_list);
        listView.setChoiceMode(ListView.CHOICE_MODE_SINGLE);
        List<String> items = new ArrayList<>();
        for (int i = 0; i < sessionCount; i++) items.add("session " + (i + 1));
        listView.setAdapter(new ArrayAdapter<>(activity, android.R.layout.simple_list_item_1, items));
        FrameLayout content = new FrameLayout(activity);
        content.addView(listView, new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        DrawerLayout.LayoutParams layoutParams = new DrawerLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        layoutParams.gravity = Gravity.LEFT;
        drawer.addView(content, layoutParams);
        activity.setContentView(drawer);
        drawer.openDrawer(Gravity.LEFT);
        return drawer;
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                field.set(target, value);
                return;
            } catch (NoSuchFieldException ignored) {
                type = type.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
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

    private static final int CTRL_SHIFT = KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON
        | KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON;

    @Test
    public void builtinCtrlShiftDigitIsConsumedBeforeJavaAndGhosttyKeyEncoding() throws Exception {
        for (boolean keyEncoding : new boolean[]{false, true}) {
            Harness harness = harness(keyEncoding, Collections.emptyList());
            ActualClient actual = useActualClient(harness);
            harness.keyDown(KeyEvent.KEYCODE_1, CTRL_SHIFT);
            harness.keyUp(KeyEvent.KEYCODE_1, CTRL_SHIFT);

            Assert.assertEquals(keyEncoding ? "Ghostty" : "Java",
                Collections.singletonList(0), actual.sessionClient.switched);
            Assert.assertTrue(keyEncoding ? "Ghostty" : "Java", harness.writes.isEmpty());
            Assert.assertTrue(keyEncoding ? "Ghostty" : "Java", harness.backend.events.isEmpty());
        }
    }

    @Test
    public void defaultCtrlShiftDigitsNineAndZeroSelectSessions() throws Exception {
        for (boolean keyEncoding : new boolean[]{false, true}) {
            Harness harness = harness(keyEncoding, Collections.emptyList());
            ActualClient actual = useActualClient(harness);
            harness.keyDown(KeyEvent.KEYCODE_9, CTRL_SHIFT);
            harness.keyUp(KeyEvent.KEYCODE_9, CTRL_SHIFT);
            harness.keyDown(KeyEvent.KEYCODE_0, CTRL_SHIFT);
            harness.keyUp(KeyEvent.KEYCODE_0, CTRL_SHIFT);

            Assert.assertEquals(keyEncoding ? "Ghostty" : "Java",
                Arrays.asList(8, 9), actual.sessionClient.switched);
            Assert.assertTrue(keyEncoding ? "Ghostty" : "Java", harness.writes.isEmpty());
            Assert.assertTrue(keyEncoding ? "Ghostty" : "Java", harness.backend.events.isEmpty());
        }
    }

    @Test
    public void disabledNumberShortcutPassesThroughForJavaAndGhostty() throws Exception {
        List<KeyboardShortcut> noDigits = Arrays.asList(
            new KeyboardShortcut('q', true, TermuxPropertyConstants.ACTION_SHORTCUT_KILL_SESSION),
            new KeyboardShortcut('t', true, TermuxPropertyConstants.ACTION_SHORTCUT_CREATE_SESSION));
        for (boolean keyEncoding : new boolean[]{false, true}) {
            Harness harness = harness(keyEncoding, Collections.emptyList());
            ActualClient actual = useActualClient(harness, false, noDigits);
            harness.keyDown(KeyEvent.KEYCODE_1, CTRL_SHIFT);
            harness.keyUp(KeyEvent.KEYCODE_1, CTRL_SHIFT);

            Assert.assertTrue(keyEncoding ? "Ghostty" : "Java", actual.sessionClient.switched.isEmpty());
            if (keyEncoding) {
                Assert.assertFalse("Ghostty should receive the disabled number chord",
                    harness.backend.events.isEmpty() && harness.writes.isEmpty());
            } else {
                Assert.assertFalse("Java session should receive the disabled number chord",
                    harness.writes.isEmpty());
            }
        }
    }

    @Test
    public void extraKeyCtrlShiftDigitFallbackIsConsumedBeforeEncoding() throws Exception {
        for (boolean keyEncoding : new boolean[]{false, true}) {
            Harness harness = harness(keyEncoding, Collections.emptyList());
            ActualClient actual = useActualClient(harness);
            harness.view.sendExtraKey(KeyEvent.KEYCODE_2, CTRL_SHIFT);

            Assert.assertEquals(keyEncoding ? "Ghostty" : "Java",
                Collections.singletonList(1), actual.sessionClient.switched);
            Assert.assertTrue(keyEncoding ? "Ghostty" : "Java", harness.writes.isEmpty());
            Assert.assertTrue(keyEncoding ? "Ghostty" : "Java", harness.backend.events.isEmpty());
        }
    }

    @Test
    public void killSessionChordIsConsumedBeforeEncoding() throws Exception {
        for (boolean keyEncoding : new boolean[]{false, true}) {
            Harness harness = harness(keyEncoding, Collections.emptyList());
            harness.session.mSessionName = "work";
            ActualClient actual = useActualClient(harness);
            harness.keyDown(KeyEvent.KEYCODE_Q, CTRL_SHIFT);
            harness.keyUp(KeyEvent.KEYCODE_Q, CTRL_SHIFT);

            Assert.assertNotNull(keyEncoding ? "Ghostty" : "Java", ShadowAlertDialog.getLatestAlertDialog());
            Assert.assertTrue(keyEncoding ? "Ghostty" : "Java", actual.sessionClient.closed.isEmpty());
            Assert.assertTrue(keyEncoding ? "Ghostty" : "Java", harness.writes.isEmpty());
            Assert.assertTrue(keyEncoding ? "Ghostty" : "Java", harness.backend.events.isEmpty());
        }
    }

    @Test
    public void extraKeyShiftedDigitMacroIsConsumedBeforeEncoding() throws Exception {
        for (boolean keyEncoding : new boolean[]{false, true}) {
            Harness harness = harness(keyEncoding, Collections.emptyList());
            ActualClient actual = useActualClient(harness);
            TerminalExtraKeys extraKeys = new TerminalExtraKeys(harness.view);
            ExtraKeyButton button = new ExtraKeyButton(
                new JSONObject("{\"macro\":\"CTRL SHIFT 1\"}"),
                ExtraKeysConstants.EXTRA_KEY_DISPLAY_MAPS.DEFAULT_CHAR_DISPLAY,
                ExtraKeysConstants.CONTROL_CHARS_ALIASES);

            extraKeys.onExtraKeyButtonClick(null, button, null);

            Assert.assertEquals(keyEncoding ? "Ghostty" : "Java",
                Collections.singletonList(0), actual.sessionClient.switched);
            Assert.assertTrue(keyEncoding ? "Ghostty" : "Java", harness.writes.isEmpty());
            Assert.assertTrue(keyEncoding ? "Ghostty" : "Java", harness.backend.events.isEmpty());
        }
    }

    @Test
    public void extraKeyCtrlShiftNineAndZeroMacrosAreConsumedBeforeEncoding() throws Exception {
        for (boolean keyEncoding : new boolean[]{false, true}) {
            Harness harness = harness(keyEncoding, Collections.emptyList());
            ActualClient actual = useActualClient(harness);
            TerminalExtraKeys extraKeys = new TerminalExtraKeys(harness.view);
            for (String digit : new String[]{"9", "0"}) {
                ExtraKeyButton button = new ExtraKeyButton(
                    new JSONObject("{\"macro\":\"CTRL SHIFT " + digit + "\"}"),
                    ExtraKeysConstants.EXTRA_KEY_DISPLAY_MAPS.DEFAULT_CHAR_DISPLAY,
                    ExtraKeysConstants.CONTROL_CHARS_ALIASES);
                extraKeys.onExtraKeyButtonClick(null, button, null);
            }

            Assert.assertEquals(keyEncoding ? "Ghostty" : "Java",
                Arrays.asList(8, 9), actual.sessionClient.switched);
            Assert.assertTrue(keyEncoding ? "Ghostty" : "Java", harness.writes.isEmpty());
            Assert.assertTrue(keyEncoding ? "Ghostty" : "Java", harness.backend.events.isEmpty());
        }
    }

    @Test
    public void unmatchedCtrlShiftWStillPassesThrough() throws Exception {
        for (boolean keyEncoding : new boolean[]{false, true}) {
            Harness harness = harness(keyEncoding, Collections.emptyList());
            ActualClient actual = useActualClient(harness);
            harness.keyDown(KeyEvent.KEYCODE_W, CTRL_SHIFT);

            Assert.assertTrue(keyEncoding ? "Ghostty" : "Java", actual.sessionClient.switched.isEmpty());
            if (keyEncoding) {
                Assert.assertEquals(1, harness.backend.events.size());
                Assert.assertEquals(TerminalKeyEvent.Key.W, harness.backend.events.get(0).key);
            } else {
                Assert.assertFalse("Java session should receive Ctrl+Shift+W", harness.writes.isEmpty());
            }
        }
    }

    @Test
    public void imeNewlineInOpenDrawerActivatesHighlightedSessionWithoutPtyInput() throws Exception {
        for (boolean keyEncoding : new boolean[]{false, true}) {
            Harness harness = harness(keyEncoding, Collections.emptyList());
            ActualClient actual = useActualClient(harness);
            DrawerLayout drawer = attachOpenDrawer(actual.activity, 3);
            ListView listView = drawer.findViewById(R.id.terminal_sessions_list);
            listView.setItemChecked(1, true);

            InputConnection inputConnection = harness.view.onCreateInputConnection(new EditorInfo());
            Assert.assertNotNull(keyEncoding ? "Ghostty" : "Java", inputConnection);
            Assert.assertTrue(keyEncoding ? "Ghostty" : "Java", inputConnection.commitText("\n", 1));

            Assert.assertEquals(keyEncoding ? "Ghostty" : "Java",
                Collections.singletonList(1), actual.sessionClient.switched);
            Assert.assertFalse(keyEncoding ? "Ghostty" : "Java", drawer.isDrawerOpen(Gravity.LEFT));
            Assert.assertTrue(keyEncoding ? "Ghostty" : "Java", harness.writes.isEmpty());
            Assert.assertTrue(keyEncoding ? "Ghostty" : "Java", harness.backend.events.isEmpty());
        }
    }

    @Test
    public void hardwareAltCtrlShiftDigitPassesThroughForJavaAndGhostty() throws Exception {
        int metaState = CTRL_SHIFT | KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON;
        for (boolean keyEncoding : new boolean[]{false, true}) {
            Harness harness = harness(keyEncoding, Collections.emptyList());
            ActualClient actual = useActualClient(harness);
            harness.keyDown(KeyEvent.KEYCODE_1, metaState);

            Assert.assertTrue(keyEncoding ? "Ghostty" : "Java", actual.sessionClient.switched.isEmpty());
            if (keyEncoding) {
                Assert.assertFalse("Ghostty should receive the Alt chord",
                    harness.backend.events.isEmpty() && harness.writes.isEmpty());
            } else {
                Assert.assertFalse("Java session should receive the Alt chord", harness.writes.isEmpty());
            }
        }
    }

    @Test
    public void extraKeyAltCtrlShiftDigitPassesThroughForJavaAndGhostty() throws Exception {
        for (boolean keyEncoding : new boolean[]{false, true}) {
            Harness harness = harness(keyEncoding, Collections.emptyList());
            ActualClient actual = useActualClient(harness, true);
            TerminalExtraKeys extraKeys = new TerminalExtraKeys(harness.view);
            ExtraKeyButton button = new ExtraKeyButton(
                new JSONObject("{\"macro\":\"CTRL SHIFT 1\"}"),
                ExtraKeysConstants.EXTRA_KEY_DISPLAY_MAPS.DEFAULT_CHAR_DISPLAY,
                ExtraKeysConstants.CONTROL_CHARS_ALIASES);

            extraKeys.onExtraKeyButtonClick(null, button, null);

            Assert.assertTrue(keyEncoding ? "Ghostty" : "Java", actual.sessionClient.switched.isEmpty());
            if (keyEncoding) {
                Assert.assertFalse("Ghostty should receive the Alt chord",
                    harness.backend.events.isEmpty() && harness.writes.isEmpty());
            } else {
                Assert.assertFalse("Java session should receive the Alt chord", harness.writes.isEmpty());
            }
        }
    }

}
