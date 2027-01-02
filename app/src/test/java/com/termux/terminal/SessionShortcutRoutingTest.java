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
import com.termux.shared.termux.extrakeys.ExtraKeysInfo;
import com.termux.shared.termux.extrakeys.ExtraKeysView;
import com.termux.shared.termux.extrakeys.SpecialButton;
import com.termux.shared.termux.extrakeys.SpecialButtonState;
import com.termux.shared.termux.terminal.io.TerminalExtraKeys;
import com.termux.app.terminal.TermuxTerminalSessionActivityClient;
import com.termux.app.terminal.TermuxTerminalViewClient;
import com.termux.app.terminal.io.KeyboardShortcut;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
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
import java.nio.charset.StandardCharsets;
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

    private static final class RecordingClient extends TermuxTerminalSessionClientBase {
        @Override public Integer getTerminalCursorStyle() {
            return TerminalConstants.CURSOR_STYLE_BLOCK;
        }
    }

    private static final class FakeBackend implements SessionBackend {
        final List<TerminalKeyEvent> events = new ArrayList<>();

        FakeBackend(boolean keyEncoding, TerminalOutput output, int columns, int rows,
                    int cellWidth, int cellHeight, Integer transcriptRows,
                    TerminalSessionClient client) {
        }

        @Override public void feed(byte[] bytes, int length) { }
        @Override public void resize(int columns, int rows, int cellWidth, int cellHeight) { }
        @Override public void reset() { }
        @Override public void updateTerminalSessionClient(TerminalSessionClient client) { }
        @Override public String getTitle() { return null; }
        @Override public TerminalViewport getViewport() { return null; }
        @Override public SessionFrame getFrame() { return null; }
        @Override public byte[] drainReplies() { return new byte[0]; }
        @Override public void complete(int exitStatus) { }
        @Override public void close() { }
        @Override public boolean supportsKeyEncoding() { return true; }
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
                    FakeBackend backend = new FakeBackend(supportsKeyEncoding, output, columns, rows,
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
        final List<String> added = new ArrayList<>();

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

        @Override
        public void addNewSession(boolean isFailSafe, String sessionName) {
            added.add(sessionName);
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

    private static List<KeyboardShortcut> configuredSessionShortcuts() {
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
        return useActualClient(harness, false, configuredSessionShortcuts());
    }

    private static ActualClient useActualClient(Harness harness, boolean readAlt) throws Exception {
        return useActualClient(harness, readAlt, configuredSessionShortcuts());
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

    private static ActualClient useFontSizeActualClient(Harness harness) throws Exception {
        List<KeyboardShortcut> shortcuts = Arrays.asList(
            new KeyboardShortcut('=', true, TermuxPropertyConstants.ACTION_SHORTCUT_FONT_SIZE_INCREASE),
            new KeyboardShortcut('-', true, TermuxPropertyConstants.ACTION_SHORTCUT_FONT_SIZE_DECREASE),
            new KeyboardShortcut(TermuxPropertyConstants.SHORTCUT_KEY_BACKSPACE_CODEPOINT, true,
                TermuxPropertyConstants.ACTION_SHORTCUT_FONT_SIZE_RESET));
        ActualClient actual = useActualClient(harness, false, shortcuts);
        setField(actual.activity, "mPreferences", TermuxAppSharedPreferences.build(actual.activity, true));
        return actual;
    }

    private static ExtraKeysView enableShiftExtraKey(TermuxActivity activity) throws Exception {
        ExtraKeysView extraKeysView = new ExtraKeysView(activity, null);
        extraKeysView.reload(new ExtraKeysInfo("[[\"SHIFT\"]]",
            ExtraKeysConstants.EXTRA_KEY_DISPLAY_MAPS.DEFAULT_CHAR_DISPLAY,
            ExtraKeysConstants.CONTROL_CHARS_ALIASES), 100f);
        SpecialButtonState state = extraKeysView.getSpecialButtons().get(SpecialButton.SHIFT);
        Assert.assertNotNull(state);
        state.setIsActive(true);
        activity.setExtraKeysView(extraKeysView);
        return extraKeysView;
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
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = harness(keyEncoding, Collections.singletonList(CTRL_SHIFT_T));
            harness.keyDown(KeyEvent.KEYCODE_T,
                KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON
                    | KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON);

            Assert.assertEquals("Ghostty",
                Collections.singletonList(TermuxPropertyConstants.ACTION_SHORTCUT_CREATE_SESSION),
                harness.client.actions);
            Assert.assertTrue("Ghostty", harness.writes.isEmpty());
            Assert.assertTrue("Ghostty", harness.backend.events.isEmpty());
        }
    }

    @Test
    public void unmatchedCtrlShiftChordPassesThroughForJavaAndGhostty() throws Exception {
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = harness(keyEncoding, Collections.singletonList(CTRL_SHIFT_T));
            harness.keyDown(KeyEvent.KEYCODE_U,
                KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON
                    | KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON);

            Assert.assertTrue("Ghostty", harness.client.actions.isEmpty());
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
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = harness(keyEncoding, Collections.singletonList(CTRL_T));
            harness.keyDown(KeyEvent.KEYCODE_T,
                KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON
                    | KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON);

            Assert.assertTrue("Ghostty", harness.client.actions.isEmpty());
            if (keyEncoding) {
                Assert.assertEquals(1, harness.backend.events.size());
            } else {
                Assert.assertFalse("Java session should receive Ctrl+Shift+T", harness.writes.isEmpty());
            }
        }
    }

    @Test
    public void legacyCtrlChordStillMatchesWithoutShift() throws Exception {
        for (boolean keyEncoding : new boolean[]{true}) {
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
    public void configuredCtrlShiftDigitIsConsumedBeforeJavaAndGhosttyKeyEncoding() throws Exception {
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = harness(keyEncoding, Collections.emptyList());
            ActualClient actual = useActualClient(harness);
            harness.keyDown(KeyEvent.KEYCODE_1, CTRL_SHIFT);
            harness.keyUp(KeyEvent.KEYCODE_1, CTRL_SHIFT);

            Assert.assertEquals("Ghostty",
                Collections.singletonList(0), actual.sessionClient.switched);
            Assert.assertTrue("Ghostty", harness.writes.isEmpty());
            Assert.assertTrue("Ghostty", harness.backend.events.isEmpty());
        }
    }

    @Test
    public void configuredCtrlShiftDigitsNineAndZeroSelectSessions() throws Exception {
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = harness(keyEncoding, Collections.emptyList());
            ActualClient actual = useActualClient(harness);
            harness.keyDown(KeyEvent.KEYCODE_9, CTRL_SHIFT);
            harness.keyUp(KeyEvent.KEYCODE_9, CTRL_SHIFT);
            harness.keyDown(KeyEvent.KEYCODE_0, CTRL_SHIFT);
            harness.keyUp(KeyEvent.KEYCODE_0, CTRL_SHIFT);

            Assert.assertEquals("Ghostty",
                Arrays.asList(8, 9), actual.sessionClient.switched);
            Assert.assertTrue("Ghostty", harness.writes.isEmpty());
            Assert.assertTrue("Ghostty", harness.backend.events.isEmpty());
        }
    }

    @Test
    public void disabledNumberShortcutPassesThroughForJavaAndGhostty() throws Exception {
        List<KeyboardShortcut> noDigits = Arrays.asList(
            new KeyboardShortcut('q', true, TermuxPropertyConstants.ACTION_SHORTCUT_KILL_SESSION),
            new KeyboardShortcut('t', true, TermuxPropertyConstants.ACTION_SHORTCUT_CREATE_SESSION));
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = harness(keyEncoding, Collections.emptyList());
            ActualClient actual = useActualClient(harness, false, noDigits);
            harness.keyDown(KeyEvent.KEYCODE_1, CTRL_SHIFT);
            harness.keyUp(KeyEvent.KEYCODE_1, CTRL_SHIFT);

            Assert.assertTrue("Ghostty", actual.sessionClient.switched.isEmpty());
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
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = harness(keyEncoding, Collections.emptyList());
            ActualClient actual = useActualClient(harness);
            harness.view.sendExtraKey(KeyEvent.KEYCODE_2, CTRL_SHIFT);

            Assert.assertEquals("Ghostty",
                Collections.singletonList(1), actual.sessionClient.switched);
            Assert.assertTrue("Ghostty", harness.writes.isEmpty());
            Assert.assertTrue("Ghostty", harness.backend.events.isEmpty());
        }
    }

    @Test
    public void killSessionChordIsConsumedBeforeEncoding() throws Exception {
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = harness(keyEncoding, Collections.emptyList());
            harness.session.mSessionName = "work";
            ActualClient actual = useActualClient(harness);
            harness.keyDown(KeyEvent.KEYCODE_Q, CTRL_SHIFT);
            harness.keyUp(KeyEvent.KEYCODE_Q, CTRL_SHIFT);

            Assert.assertNotNull("Ghostty", ShadowAlertDialog.getLatestAlertDialog());
            Assert.assertTrue("Ghostty", actual.sessionClient.closed.isEmpty());
            Assert.assertTrue("Ghostty", harness.writes.isEmpty());
            Assert.assertTrue("Ghostty", harness.backend.events.isEmpty());
        }
    }

    @Test
    public void extraKeyShiftedDigitMacroIsConsumedBeforeEncoding() throws Exception {
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = harness(keyEncoding, Collections.emptyList());
            ActualClient actual = useActualClient(harness);
            TerminalExtraKeys extraKeys = new TerminalExtraKeys(harness.view);
            ExtraKeyButton button = new ExtraKeyButton(
                new JSONObject("{\"macro\":\"CTRL SHIFT 1\"}"),
                ExtraKeysConstants.EXTRA_KEY_DISPLAY_MAPS.DEFAULT_CHAR_DISPLAY,
                ExtraKeysConstants.CONTROL_CHARS_ALIASES);

            extraKeys.onExtraKeyButtonClick(null, button, null);

            Assert.assertEquals("Ghostty",
                Collections.singletonList(0), actual.sessionClient.switched);
            Assert.assertTrue("Ghostty", harness.writes.isEmpty());
            Assert.assertTrue("Ghostty", harness.backend.events.isEmpty());
        }
    }

    @Test
    public void extraKeyCtrlShiftLetterMacroCreatesSession() throws Exception {
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = harness(keyEncoding, Collections.emptyList());
            ActualClient actual = useActualClient(harness);
            TerminalExtraKeys extraKeys = new TerminalExtraKeys(harness.view);
            ExtraKeyButton button = new ExtraKeyButton(
                new JSONObject("{\"macro\":\"CTRL SHIFT T\"}"),
                ExtraKeysConstants.EXTRA_KEY_DISPLAY_MAPS.DEFAULT_CHAR_DISPLAY,
                ExtraKeysConstants.CONTROL_CHARS_ALIASES);

            extraKeys.onExtraKeyButtonClick(null, button, null);

            Assert.assertEquals("Ghostty",
                Collections.singletonList(null), actual.sessionClient.added);
            Assert.assertTrue("Ghostty", harness.writes.isEmpty());
            Assert.assertTrue("Ghostty", harness.backend.events.isEmpty());
        }
    }

    @Test
    public void extraKeyCtrlShiftNineAndZeroMacrosAreConsumedBeforeEncoding() throws Exception {
        for (boolean keyEncoding : new boolean[]{true}) {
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

            Assert.assertEquals("Ghostty",
                Arrays.asList(8, 9), actual.sessionClient.switched);
            Assert.assertTrue("Ghostty", harness.writes.isEmpty());
            Assert.assertTrue("Ghostty", harness.backend.events.isEmpty());
        }
    }

    @Test
    public void unmatchedCtrlShiftWStillPassesThrough() throws Exception {
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = harness(keyEncoding, Collections.emptyList());
            ActualClient actual = useActualClient(harness);
            harness.keyDown(KeyEvent.KEYCODE_W, CTRL_SHIFT);

            Assert.assertTrue("Ghostty", actual.sessionClient.switched.isEmpty());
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
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = harness(keyEncoding, Collections.emptyList());
            ActualClient actual = useActualClient(harness);
            DrawerLayout drawer = attachOpenDrawer(actual.activity, 3);
            ListView listView = drawer.findViewById(R.id.terminal_sessions_list);
            listView.setItemChecked(1, true);

            InputConnection inputConnection = harness.view.onCreateInputConnection(new EditorInfo());
            Assert.assertNotNull("Ghostty", inputConnection);
            Assert.assertTrue("Ghostty", inputConnection.commitText("\n", 1));

            Assert.assertEquals("Ghostty",
                Collections.singletonList(1), actual.sessionClient.switched);
            Assert.assertFalse("Ghostty", drawer.isDrawerOpen(Gravity.LEFT));
            Assert.assertTrue("Ghostty", harness.writes.isEmpty());
            Assert.assertTrue("Ghostty", harness.backend.events.isEmpty());
        }
    }

    @Test
    public void fontSizeShortcutsChangeAndResetFontSizeWithoutReachingTerminal() throws Exception {
        Harness harness = harness(true, Collections.emptyList());
        ActualClient actual = useFontSizeActualClient(harness);
        TermuxAppSharedPreferences preferences = actual.activity.getPreferences();
        int initial = preferences.getFontSize();

        harness.keyDown(KeyEvent.KEYCODE_EQUALS, CTRL_SHIFT);
        harness.keyUp(KeyEvent.KEYCODE_EQUALS, CTRL_SHIFT);
        Assert.assertEquals(initial + 2, preferences.getFontSize());

        harness.keyDown(KeyEvent.KEYCODE_MINUS, CTRL_SHIFT);
        harness.keyUp(KeyEvent.KEYCODE_MINUS, CTRL_SHIFT);
        Assert.assertEquals(initial, preferences.getFontSize());

        harness.keyDown(KeyEvent.KEYCODE_EQUALS, CTRL_SHIFT);
        harness.keyUp(KeyEvent.KEYCODE_EQUALS, CTRL_SHIFT);
        harness.keyDown(KeyEvent.KEYCODE_EQUALS, CTRL_SHIFT);
        harness.keyUp(KeyEvent.KEYCODE_EQUALS, CTRL_SHIFT);
        Assert.assertEquals(initial + 4, preferences.getFontSize());

        harness.keyDown(KeyEvent.KEYCODE_DEL, CTRL_SHIFT);
        harness.keyUp(KeyEvent.KEYCODE_DEL, CTRL_SHIFT);
        Assert.assertEquals(initial, preferences.getFontSize());
        Assert.assertTrue(harness.writes.isEmpty());
        Assert.assertTrue(harness.backend.events.isEmpty());
    }

    @Test
    public void fontSizeExtraKeyMacrosAreConsumed() throws Exception {
        Harness harness = harness(true, Collections.emptyList());
        ActualClient actual = useFontSizeActualClient(harness);
        TermuxAppSharedPreferences preferences = actual.activity.getPreferences();
        int initial = preferences.getFontSize();
        TerminalExtraKeys extraKeys = new TerminalExtraKeys(harness.view);

        extraKeys.onExtraKeyButtonClick(null, new ExtraKeyButton(
            new JSONObject("{\"macro\":\"CTRL SHIFT =\"}"),
            ExtraKeysConstants.EXTRA_KEY_DISPLAY_MAPS.DEFAULT_CHAR_DISPLAY,
            ExtraKeysConstants.CONTROL_CHARS_ALIASES), null);
        Assert.assertEquals(initial + 2, preferences.getFontSize());

        extraKeys.onExtraKeyButtonClick(null, new ExtraKeyButton(
            new JSONObject("{\"macro\":\"CTRL SHIFT -\"}"),
            ExtraKeysConstants.EXTRA_KEY_DISPLAY_MAPS.DEFAULT_CHAR_DISPLAY,
            ExtraKeysConstants.CONTROL_CHARS_ALIASES), null);
        Assert.assertEquals(initial, preferences.getFontSize());

        extraKeys.onExtraKeyButtonClick(null, new ExtraKeyButton(
            new JSONObject("{\"macro\":\"CTRL SHIFT =\"}"),
            ExtraKeysConstants.EXTRA_KEY_DISPLAY_MAPS.DEFAULT_CHAR_DISPLAY,
            ExtraKeysConstants.CONTROL_CHARS_ALIASES), null);
        extraKeys.onExtraKeyButtonClick(null, new ExtraKeyButton(
            new JSONObject("{\"macro\":\"CTRL SHIFT BKSP\"}"),
            ExtraKeysConstants.EXTRA_KEY_DISPLAY_MAPS.DEFAULT_CHAR_DISPLAY,
            ExtraKeysConstants.CONTROL_CHARS_ALIASES), null);
        Assert.assertEquals(initial, preferences.getFontSize());
        Assert.assertTrue(harness.writes.isEmpty());
        Assert.assertTrue(harness.backend.events.isEmpty());
    }

    @Test
    public void fontSizeCodePointFallbackHandlesShiftedPunctuation() throws Exception {
        Harness harness = harness(true, Collections.emptyList());
        ActualClient actual = useFontSizeActualClient(harness);
        TermuxAppSharedPreferences preferences = actual.activity.getPreferences();
        int initial = preferences.getFontSize();

        Assert.assertTrue(actual.viewClient.onCodePoint('+', true, false, harness.session));
        Assert.assertEquals(initial + 2, preferences.getFontSize());

        Assert.assertTrue(actual.viewClient.onCodePoint('_', true, false, harness.session));
        Assert.assertEquals(initial, preferences.getFontSize());
        Assert.assertTrue(harness.writes.isEmpty());
        Assert.assertTrue(harness.backend.events.isEmpty());
    }

    @Test
    public void unmatchedShiftedPunctuationConsumesOneShotShiftExtraKey() throws Exception {
        Harness harness = harness(true, Collections.emptyList());
        ActualClient actual = useActualClient(harness, false, Collections.emptyList());
        ExtraKeysView extraKeysView = enableShiftExtraKey(actual.activity);
        Assert.assertEquals(Boolean.TRUE, extraKeysView.readSpecialButton(SpecialButton.SHIFT, false));

        Assert.assertFalse(actual.viewClient.onCodePoint('+', true, false, harness.session));

        Assert.assertEquals(Boolean.FALSE, extraKeysView.readSpecialButton(SpecialButton.SHIFT, false));
        Assert.assertTrue(harness.writes.isEmpty());
        Assert.assertTrue(harness.backend.events.isEmpty());
    }

    @Test
    public void fontSizeShortcutsClampAtMinAndMaxAndResetToDefault() throws Exception {
        Harness harness = harness(true, Collections.emptyList());
        ActualClient actual = useFontSizeActualClient(harness);
        TermuxAppSharedPreferences preferences = actual.activity.getPreferences();
        int[] defaultSizes = TermuxAppSharedPreferences.getDefaultFontSizes(actual.activity);
        int min = defaultSizes[1];
        int max = defaultSizes[2];
        int defaultSize = defaultSizes[0];

        preferences.setFontSize(min);
        harness.keyDown(KeyEvent.KEYCODE_MINUS, CTRL_SHIFT);
        harness.keyUp(KeyEvent.KEYCODE_MINUS, CTRL_SHIFT);
        Assert.assertEquals(min, preferences.getFontSize());

        preferences.setFontSize(max);
        harness.keyDown(KeyEvent.KEYCODE_EQUALS, CTRL_SHIFT);
        harness.keyUp(KeyEvent.KEYCODE_EQUALS, CTRL_SHIFT);
        Assert.assertEquals(max, preferences.getFontSize());

        preferences.setFontSize(max);
        harness.keyDown(KeyEvent.KEYCODE_DEL, CTRL_SHIFT);
        harness.keyUp(KeyEvent.KEYCODE_DEL, CTRL_SHIFT);
        Assert.assertEquals(defaultSize, preferences.getFontSize());
        Assert.assertTrue(harness.writes.isEmpty());
        Assert.assertTrue(harness.backend.events.isEmpty());
    }

    @Test
    public void hardwareAltCtrlShiftDigitPassesThroughForJavaAndGhostty() throws Exception {
        int metaState = CTRL_SHIFT | KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON;
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = harness(keyEncoding, Collections.emptyList());
            ActualClient actual = useActualClient(harness);
            harness.keyDown(KeyEvent.KEYCODE_1, metaState);

            Assert.assertTrue("Ghostty", actual.sessionClient.switched.isEmpty());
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
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = harness(keyEncoding, Collections.emptyList());
            ActualClient actual = useActualClient(harness, true);
            TerminalExtraKeys extraKeys = new TerminalExtraKeys(harness.view);
            ExtraKeyButton button = new ExtraKeyButton(
                new JSONObject("{\"macro\":\"CTRL SHIFT 1\"}"),
                ExtraKeysConstants.EXTRA_KEY_DISPLAY_MAPS.DEFAULT_CHAR_DISPLAY,
                ExtraKeysConstants.CONTROL_CHARS_ALIASES);

            extraKeys.onExtraKeyButtonClick(null, button, null);

            Assert.assertTrue("Ghostty", actual.sessionClient.switched.isEmpty());
            if (keyEncoding) {
                Assert.assertFalse("Ghostty should receive the Alt chord",
                    harness.backend.events.isEmpty() && harness.writes.isEmpty());
            } else {
                Assert.assertFalse("Java session should receive the Alt chord", harness.writes.isEmpty());
            }
        }
    }

    private static ExtraKeysView enableCtrlAltShiftExtraKeys(TermuxActivity activity) throws Exception {
        ExtraKeysView extraKeysView = new ExtraKeysView(activity, null);
        extraKeysView.reload(new ExtraKeysInfo("[[\"CTRL\",\"ALT\",\"SHIFT\"]]",
            ExtraKeysConstants.EXTRA_KEY_DISPLAY_MAPS.DEFAULT_CHAR_DISPLAY,
            ExtraKeysConstants.CONTROL_CHARS_ALIASES), 100f);
        activity.setExtraKeysView(extraKeysView);
        return extraKeysView;
    }

    @Test
    public void imeCommittedTextEncodesStickyModifiersAsKeyTaps() throws Exception {
        Harness harness = harness(true, Collections.emptyList());
        ActualClient actual = useActualClient(harness, false, Collections.emptyList());
        ExtraKeysView extraKeysView = enableCtrlAltShiftExtraKeys(actual.activity);
        InputConnection ic = harness.view.onCreateInputConnection(new EditorInfo());
        Assert.assertNotNull(ic);

        extraKeysView.getSpecialButtons().get(SpecialButton.CTRL).setIsActive(true);
        extraKeysView.getSpecialButtons().get(SpecialButton.ALT).setIsActive(true);
        Assert.assertTrue(ic.commitText("cx", 1));
        Assert.assertEquals(2, harness.backend.events.size());
        TerminalKeyEvent press = harness.backend.events.get(0);
        TerminalKeyEvent release = harness.backend.events.get(1);
        Assert.assertEquals(TerminalKeyEvent.Key.UNIDENTIFIED, press.key);
        Assert.assertEquals(TerminalKeyEvent.Action.PRESS, press.action);
        Assert.assertEquals(TerminalKeyEvent.MOD_CTRL | TerminalKeyEvent.MOD_ALT, press.mods);
        Assert.assertEquals('c', press.unshiftedCodepoint);
        Assert.assertArrayEquals(new byte[]{'c'}, press.getUtf8());
        Assert.assertEquals(TerminalKeyEvent.Action.RELEASE, release.action);
        Assert.assertEquals(press.mods, release.mods);
        Assert.assertEquals(1, harness.writes.size());
        Assert.assertArrayEquals(new byte[]{'x'}, harness.writes.get(0));
        Assert.assertEquals(Boolean.FALSE, extraKeysView.readSpecialButton(SpecialButton.CTRL, false));
        Assert.assertEquals(Boolean.FALSE, extraKeysView.readSpecialButton(SpecialButton.ALT, false));
    }

    @Test
    public void physicalModifierDownAndUpPreserveStickyModifiersForImeCommit() throws Exception {
        int[] keys = {KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_SHIFT_LEFT};
        int[] metaStates = {KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON,
            KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON,
            KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON};
        for (int i = 0; i < keys.length; i++) {
            Harness harness = harness(true, Collections.emptyList());
            ActualClient actual = useActualClient(harness, false, Collections.emptyList());
            ExtraKeysView extraKeys = enableCtrlAltShiftExtraKeys(actual.activity);
            extraKeys.getSpecialButtons().get(SpecialButton.CTRL).setIsActive(true);
            extraKeys.getSpecialButtons().get(SpecialButton.ALT).setIsActive(true);
            extraKeys.getSpecialButtons().get(SpecialButton.SHIFT).setIsActive(true);

            harness.keyDown(keys[i], metaStates[i]);
            harness.keyUp(keys[i], 0);
            harness.backend.events.clear();
            InputConnection ic = harness.view.onCreateInputConnection(new EditorInfo());
            Assert.assertTrue(ic.commitText("c", 1));
            Assert.assertEquals(2, harness.backend.events.size());
            TerminalKeyEvent press = harness.backend.events.get(0);
            Assert.assertEquals(TerminalKeyEvent.MOD_CTRL | TerminalKeyEvent.MOD_ALT | TerminalKeyEvent.MOD_SHIFT, press.mods);
            Assert.assertEquals('c', press.unshiftedCodepoint);
            Assert.assertEquals(Boolean.FALSE, extraKeys.readSpecialButton(SpecialButton.CTRL, false));
            Assert.assertEquals(Boolean.FALSE, extraKeys.readSpecialButton(SpecialButton.ALT, false));
            Assert.assertEquals(Boolean.FALSE, extraKeys.readSpecialButton(SpecialButton.SHIFT, false));
        }
    }

    @Test
    public void imeStickyShiftEncodesKnownModifiersAndPreservesRemainingText() throws Exception {
        Harness harness = harness(true, Collections.emptyList());
        ActualClient actual = useActualClient(harness, false, Collections.emptyList());
        ExtraKeysView extraKeys = enableCtrlAltShiftExtraKeys(actual.activity);
        InputConnection ic = harness.view.onCreateInputConnection(new EditorInfo());
        for (SpecialButton other : new SpecialButton[]{null, SpecialButton.CTRL, SpecialButton.ALT}) {
            for (String text : new String[]{"a", "A", "!"}) {
                extraKeys.getSpecialButtons().get(SpecialButton.SHIFT).setIsActive(true);
                if (other != null) extraKeys.getSpecialButtons().get(other).setIsActive(true);
                Assert.assertTrue(ic.commitText(text + "x", 1));
                Assert.assertEquals(2, harness.backend.events.size());
                TerminalKeyEvent press = harness.backend.events.get(0);
                int otherMod = other == SpecialButton.CTRL ? TerminalKeyEvent.MOD_CTRL
                    : other == SpecialButton.ALT ? TerminalKeyEvent.MOD_ALT : 0;
                Assert.assertEquals(TerminalKeyEvent.MOD_SHIFT | otherMod, press.mods);
                Assert.assertEquals(TerminalKeyEvent.Key.UNIDENTIFIED, press.key);
                Assert.assertEquals(text.equals("!") ? '!' : 'a', press.unshiftedCodepoint);
                Assert.assertArrayEquals(text.equals("!") ? new byte[]{'!'} : new byte[]{'A'}, press.getUtf8());
                Assert.assertEquals(TerminalKeyEvent.Action.RELEASE, harness.backend.events.get(1).action);
                Assert.assertArrayEquals(new byte[]{'x'}, harness.writes.get(harness.writes.size() - 1));
                harness.backend.events.clear();
                harness.writes.clear();
            }
        }
    }

    @Test
    public void imeComposingTextPreservesOneShotShiftAndRemainingText() throws Exception {
        Harness harness = harness(true, Collections.emptyList());
        ActualClient actual = useActualClient(harness, false, Collections.emptyList());
        ExtraKeysView extraKeys = enableCtrlAltShiftExtraKeys(actual.activity);
        InputConnection ic = harness.view.onCreateInputConnection(new EditorInfo());
        extraKeys.getSpecialButtons().get(SpecialButton.SHIFT).setIsActive(true);
        Assert.assertTrue(ic.setComposingText("ab", 1));
        Assert.assertTrue(ic.finishComposingText());
        Assert.assertEquals(2, harness.backend.events.size());
        Assert.assertEquals(TerminalKeyEvent.MOD_SHIFT, harness.backend.events.get(0).mods);
        Assert.assertArrayEquals(new byte[]{'A'}, harness.backend.events.get(0).getUtf8());
        Assert.assertEquals(1, harness.writes.size());
        Assert.assertArrayEquals(new byte[]{'b'}, harness.writes.get(0));
    }

    @Test
    public void imeControlCharacterAndAltUnicodeUseKeyEncoder() throws Exception {
        Harness harness = harness(true, Collections.emptyList());
        ActualClient actual = useActualClient(harness, false, Collections.emptyList());
        ExtraKeysView extraKeysView = enableCtrlAltShiftExtraKeys(actual.activity);
        InputConnection ic = harness.view.onCreateInputConnection(new EditorInfo());
        Assert.assertNotNull(ic);

        Assert.assertTrue(ic.commitText("\u0003", 1));
        TerminalKeyEvent ctrl = harness.backend.events.get(0);
        Assert.assertEquals(TerminalKeyEvent.MOD_CTRL, ctrl.mods);
        Assert.assertEquals('c', ctrl.unshiftedCodepoint);
        harness.backend.events.clear();

        extraKeysView.getSpecialButtons().get(SpecialButton.ALT).setIsActive(true);
        Assert.assertTrue(ic.commitText("é", 1));
        TerminalKeyEvent alt = harness.backend.events.get(0);
        Assert.assertEquals(TerminalKeyEvent.MOD_ALT, alt.mods);
        Assert.assertEquals('é', alt.unshiftedCodepoint);
        Assert.assertEquals(2, harness.backend.events.size());
    }

    @Test
    public void imeShiftUnicodePreservesPreUppercaseCodePoint() throws Exception {
        Harness harness = harness(true, Collections.emptyList());
        ActualClient actual = useActualClient(harness, false, Collections.emptyList());
        ExtraKeysView extraKeys = enableCtrlAltShiftExtraKeys(actual.activity);
        extraKeys.getSpecialButtons().get(SpecialButton.SHIFT).setIsActive(true);

        Assert.assertTrue(harness.view.onCreateInputConnection(new EditorInfo()).commitText("é", 1));
        Assert.assertEquals(2, harness.backend.events.size());
        TerminalKeyEvent press = harness.backend.events.get(0);
        Assert.assertEquals(TerminalKeyEvent.MOD_SHIFT, press.mods);
        Assert.assertEquals('é', press.unshiftedCodepoint);
        Assert.assertArrayEquals("É".getBytes(StandardCharsets.UTF_8), press.getUtf8());
        Assert.assertEquals(TerminalKeyEvent.Action.RELEASE, harness.backend.events.get(1).action);
    }

    @Test
    public void imeControlKeysPreserveKnownShiftAndUnshiftedLetters() throws Exception {
        Harness harness = harness(true, Collections.emptyList());
        ActualClient actual = useActualClient(harness, false, Collections.emptyList());
        ExtraKeysView extraKeys = enableCtrlAltShiftExtraKeys(actual.activity);
        InputConnection ic = harness.view.onCreateInputConnection(new EditorInfo());
        for (String text : new String[]{"i", "m", "[", "C"}) {
            extraKeys.getSpecialButtons().get(SpecialButton.CTRL).setIsActive(true);
            Assert.assertTrue(ic.commitText(text, 1));
            TerminalKeyEvent press = harness.backend.events.get(0);
            Assert.assertEquals(TerminalKeyEvent.MOD_CTRL, press.mods);
            Assert.assertEquals(Character.toLowerCase(text.charAt(0)), press.unshiftedCodepoint);
            harness.backend.events.clear();
        }
        extraKeys.getSpecialButtons().get(SpecialButton.CTRL).setIsActive(true);
        extraKeys.getSpecialButtons().get(SpecialButton.SHIFT).setIsActive(true);
        Assert.assertTrue(ic.commitText("c", 1));
        TerminalKeyEvent shifted = harness.backend.events.get(0);
        Assert.assertEquals(TerminalKeyEvent.MOD_CTRL | TerminalKeyEvent.MOD_SHIFT, shifted.mods);
        Assert.assertEquals('c', shifted.unshiftedCodepoint);
        Assert.assertArrayEquals(new byte[]{'C'}, shifted.getUtf8());
        harness.backend.events.clear();
        Assert.assertTrue(ic.commitText("\t", 1));
        Assert.assertEquals('i', harness.backend.events.get(0).unshiftedCodepoint);
        Assert.assertEquals(TerminalKeyEvent.MOD_CTRL, harness.backend.events.get(0).mods);
    }

    @Test
    public void imeCommittedEnterUsesStickyExtraKeyModifiers() throws Exception {
        Harness harness = harness(true, Collections.emptyList());
        ActualClient actual = useActualClient(harness, false, Collections.emptyList());
        ExtraKeysView extraKeysView = enableCtrlAltShiftExtraKeys(actual.activity);
        InputConnection ic = harness.view.onCreateInputConnection(new EditorInfo());
        Assert.assertNotNull(ic);

        SpecialButton[] buttons = {SpecialButton.CTRL, SpecialButton.ALT, SpecialButton.SHIFT};
        int[] expectedMods = {TerminalKeyEvent.MOD_CTRL, TerminalKeyEvent.MOD_ALT, TerminalKeyEvent.MOD_SHIFT};
        for (String committed : new String[]{"\n", "\r"}) {
            for (int i = 0; i < buttons.length; i++) {
                extraKeysView.getSpecialButtons().get(buttons[i]).setIsActive(true);
                Assert.assertTrue("Ghostty", ic.commitText(committed, 1));
                Assert.assertEquals("Ghostty", 2, harness.backend.events.size());
                Assert.assertEquals(TerminalKeyEvent.Key.ENTER, harness.backend.events.get(0).key);
                Assert.assertEquals(expectedMods[i], harness.backend.events.get(0).mods);
                Assert.assertEquals(TerminalKeyEvent.Action.PRESS, harness.backend.events.get(0).action);
                Assert.assertEquals(TerminalKeyEvent.Action.RELEASE, harness.backend.events.get(1).action);
                // The consumed modifier remains part of the key lifecycle.
                Assert.assertEquals(expectedMods[i], harness.backend.events.get(1).mods);
                Assert.assertTrue("Ghostty", harness.writes.isEmpty());
                Assert.assertEquals(Boolean.FALSE,
                    extraKeysView.readSpecialButton(buttons[i], false));
                harness.backend.events.clear();
            }
        }

        Assert.assertTrue("Ghostty", ic.commitText("\n", 1));
        Assert.assertEquals("Ghostty", 2, harness.backend.events.size());
        Assert.assertEquals(TerminalKeyEvent.Key.ENTER, harness.backend.events.get(0).key);
        Assert.assertEquals(0, harness.backend.events.get(0).mods);
        Assert.assertEquals(0, harness.backend.events.get(1).mods);
        harness.backend.events.clear();

        extraKeysView.getSpecialButtons().get(SpecialButton.CTRL).setIsActive(true);
        extraKeysView.getSpecialButtons().get(SpecialButton.ALT).setIsActive(true);
        Assert.assertTrue("Ghostty", ic.commitText("\n", 1));
        Assert.assertEquals("Ghostty", 2, harness.backend.events.size());
        Assert.assertEquals(TerminalKeyEvent.Key.ENTER, harness.backend.events.get(0).key);
        Assert.assertEquals(TerminalKeyEvent.MOD_CTRL | TerminalKeyEvent.MOD_ALT,
            harness.backend.events.get(0).mods);
    }

}
