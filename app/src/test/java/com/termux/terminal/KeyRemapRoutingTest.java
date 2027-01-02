package com.termux.terminal;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.net.Uri;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.FrameLayout;
import android.widget.ListView;

import androidx.drawerlayout.widget.DrawerLayout;

import com.termux.R;
import com.termux.app.TerminalTestProperties;
import com.termux.app.TermuxActivity;
import com.termux.app.terminal.TermuxTerminalSessionActivityClient;
import com.termux.app.terminal.TermuxTerminalViewClient;
import com.termux.shared.termux.extrakeys.ExtraKeyButton;
import com.termux.shared.termux.extrakeys.ExtraKeysConstants;
import com.termux.shared.termux.extrakeys.ExtraKeysInfo;
import com.termux.shared.termux.extrakeys.ExtraKeysView;
import com.termux.shared.termux.extrakeys.SpecialButton;
import com.termux.shared.termux.extrakeys.SpecialButtonState;
import com.termux.shared.termux.terminal.io.TerminalExtraKeys;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.view.TerminalView;
import com.termux.view.textselection.TextSelectionCursorController;

import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class KeyRemapRoutingTest {

    private static final int CTRL = KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON;
    private static final int SHIFT = KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON;
    private static final int CTRL_SHIFT = CTRL | SHIFT;
    private static final int ALT = KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON;
    private static final byte[] ESC_DEL = new byte[]{27, 127};

    private static final class FakeBackend implements SessionBackend {
        final List<TerminalKeyEvent> events = new ArrayList<>();
        String pastedText;
        byte[] pastedImage;
        int pasteCalls;
        int pasteImageCalls;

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
        @Override public boolean pasteText(String text) {
            pasteCalls++;
            pastedText = text;
            return true;
        }
        @Override public boolean pasteImage(byte[] imagePng) {
            pasteImageCalls++;
            pastedImage = imagePng;
            return true;
        }
    }

    private static final class RecordingActivityClient extends TermuxTerminalSessionActivityClient {
        final List<Integer> switched = new ArrayList<>();
        final List<Boolean> switchedDirections = new ArrayList<>();
        final List<TerminalSession> closed = new ArrayList<>();
        final List<String> added = new ArrayList<>();
        final List<TerminalSession> renamed = new ArrayList<>();
        final List<TerminalSession> killDialogs = new ArrayList<>();

        RecordingActivityClient(TermuxActivity activity) {
            super(activity);
        }

        @Override public void switchToSession(int index) { switched.add(index); }
        @Override public void switchToSession(boolean forward) { switchedDirections.add(forward); }
        @Override public void closeSession(TerminalSession session) { closed.add(session); }
        @Override public void addNewSession(boolean isFailSafe, String sessionName) { added.add(sessionName); }
        @Override public void renameSession(TerminalSession session) { renamed.add(session); }
        @Override public void showKillSessionDialog(TerminalSession session) { killDialogs.add(session); }
    }

    private static final class Harness {
        final TermuxActivity activity;
        final DrawerLayout drawer;
        final TerminalView view;
        final FakeBackend backend;
        final TerminalSession session;
        final TermuxTerminalViewClient viewClient;
        final RecordingActivityClient sessionClient;
        final TermuxAppSharedProperties properties;
        final boolean keyEncoding;
        final List<byte[]> writes = new ArrayList<>();

        Harness(boolean keyEncoding, String keyRemap) throws Exception {
            this.keyEncoding = keyEncoding;
            activity = Robolectric.buildActivity(TermuxActivity.class).get();
            drawer = attachDrawer(activity);
            setField(activity, "mIsVisible", true);

            properties = TerminalTestProperties.install(activity);
            setField(activity, "mProperties", properties);

            sessionClient = new RecordingActivityClient(activity);
            FakeBackend[] holder = new FakeBackend[1];
            session = new TerminalSession("/system/bin/sh", "/",
                new String[]{"/system/bin/sh"}, new String[0], 10,
                sessionClient, (output, columns, rows, cellWidth, cellHeight, transcriptRows, client) -> {
                    FakeBackend backend = new FakeBackend(keyEncoding, output, columns, rows,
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

            view = new TerminalView(activity, null);
            viewClient = new TermuxTerminalViewClient(activity, sessionClient);
            view.setTerminalViewClient(viewClient);
            setField(activity, "mTerminalView", view);
            setField(view, "mTermSession", session);
            if (keyRemap != null) {
                TerminalTestProperties.setProperty(properties,
                    TermuxPropertyConstants.KEY_KEY_REMAP, keyRemap);
            }
            viewClient.onReloadProperties();
        }

        void setProperty(String key, String value) {
            TerminalTestProperties.setProperty(properties, key, value);
            viewClient.onReloadProperties();
        }

        void writeRawProperties(String content) throws Exception {
            Files.write(properties.getPropertiesFile().toPath(),
                content.getBytes(StandardCharsets.UTF_8));
            properties.loadTermuxPropertiesFromDisk();
            viewClient.onReloadProperties();
        }

        void keyDown(int keyCode, int metaState) {
            KeyEvent event = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, keyCode, 0, metaState);
            Assert.assertTrue(view.onKeyDown(keyCode, event));
        }

        void keyUp(int keyCode, int metaState) {
            KeyEvent event = new KeyEvent(0, 0, KeyEvent.ACTION_UP, keyCode, 0, metaState);
            Assert.assertTrue(view.onKeyUp(keyCode, event));
        }

        void tap(int keyCode, int metaState) {
            keyDown(keyCode, metaState);
            keyUp(keyCode, metaState);
        }

        void clearOutput() {
            backend.events.clear();
            writes.clear();
        }

        void enableShiftExtraKey() throws Exception {
            enableExtraKeyModifiers(SpecialButton.SHIFT);
        }

        void enableExtraKeyModifiers(SpecialButton... activeButtons) throws Exception {
            StringBuilder matrix = new StringBuilder("[[");
            for (int i = 0; i < activeButtons.length; i++) {
                if (i > 0) matrix.append(',');
                matrix.append('"').append(activeButtons[i].getKey()).append('"');
            }
            matrix.append("]]");
            ExtraKeysView extraKeysView = new ExtraKeysView(activity, null);
            extraKeysView.reload(new ExtraKeysInfo(matrix.toString(),
                ExtraKeysConstants.EXTRA_KEY_DISPLAY_MAPS.DEFAULT_CHAR_DISPLAY,
                ExtraKeysConstants.CONTROL_CHARS_ALIASES), 100f);
            for (SpecialButton button : activeButtons) {
                SpecialButtonState state = extraKeysView.getSpecialButtons().get(button);
                Assert.assertNotNull(state);
                state.setIsActive(true);
            }
            activity.setExtraKeysView(extraKeysView);
        }

        boolean isExtraKeyActive(SpecialButton button) {
            Boolean active = activity.getExtraKeysView().readSpecialButton(button, false);
            return active != null && active;
        }
    }

    private static DrawerLayout attachDrawer(TermuxActivity activity) {
        DrawerLayout drawer = new DrawerLayout(activity);
        drawer.setId(R.id.drawer_layout);
        ListView listView = new ListView(activity);
        listView.setId(R.id.terminal_sessions_list);
        listView.setChoiceMode(ListView.CHOICE_MODE_SINGLE);
        List<String> items = new ArrayList<>();
        items.add("session 1");
        items.add("session 2");
        listView.setAdapter(new ArrayAdapter<>(activity, android.R.layout.simple_list_item_1, items));
        FrameLayout content = new FrameLayout(activity);
        content.addView(listView, new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        DrawerLayout.LayoutParams layoutParams = new DrawerLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        layoutParams.gravity = Gravity.LEFT;
        drawer.addView(content, layoutParams);
        activity.setContentView(drawer);
        return drawer;
    }

    private static TextSelectionCursorController selectText(TerminalView view, String selectedText) throws Exception {
        TerminalViewport viewport = (TerminalViewport) Proxy.newProxyInstance(
            TerminalViewport.class.getClassLoader(), new Class<?>[]{TerminalViewport.class},
            (proxy, method, args) -> {
                if ("getSelectedText".equals(method.getName())) return selectedText;
                Class<?> type = method.getReturnType();
                if (type == boolean.class) return false;
                if (type == int.class) return 0;
                if (type == String.class) return "";
                return null;
            });
        setField(view, "mViewport", viewport);
        TextSelectionCursorController controller = new TextSelectionCursorController(view);
        setField(view, "mTextSelectionCursorController", controller);
        setField(controller, "mIsSelectingText", true);
        setField(controller, "mSelX1", 0);
        setField(controller, "mSelY1", 0);
        setField(controller, "mSelX2", Math.max(0, selectedText.length() - 1));
        setField(controller, "mSelY2", 0);
        setField(controller, "mShowStartTime", 0L);
        setField(controller, "mActionMode", null);
        return controller;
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

    private static ClipboardManager clipboard(Context context) {
        return (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
    }

    private static String clipboardText(Harness harness) {
        ClipData clip = clipboard(harness.activity).getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) return null;
        CharSequence text = clip.getItemAt(0).getText();
        return text == null ? null : text.toString();
    }

    private static void assertPressAndRelease(Harness harness, TerminalKeyEvent.Key key, int mods) {
        Assert.assertEquals(2, harness.backend.events.size());
        TerminalKeyEvent press = harness.backend.events.get(0);
        Assert.assertEquals(key, press.key);
        Assert.assertEquals(TerminalKeyEvent.Action.PRESS, press.action);
        Assert.assertEquals(mods, press.mods);
        Assert.assertEquals(0, press.consumedMods);
        Assert.assertEquals(0, press.getUtf8().length);
        Assert.assertEquals(0, press.unshiftedCodepoint);
        TerminalKeyEvent release = harness.backend.events.get(1);
        Assert.assertEquals(key, release.key);
        Assert.assertEquals(TerminalKeyEvent.Action.RELEASE, release.action);
        Assert.assertEquals(mods, release.mods);
    }

    private static void assertBytes(List<byte[]> writes, byte[] expected) {
        Assert.assertEquals(1, writes.size());
        Assert.assertArrayEquals(expected, writes.get(0));
    }

    private static void clickExtraKey(TerminalView view, String key) throws Exception {
        TerminalExtraKeys extraKeys = new TerminalExtraKeys(view);
        ExtraKeyButton button = new ExtraKeyButton(
            new JSONObject().put("key", key),
            ExtraKeysConstants.EXTRA_KEY_DISPLAY_MAPS.DEFAULT_CHAR_DISPLAY,
            ExtraKeysConstants.CONTROL_CHARS_ALIASES);
        extraKeys.onExtraKeyButtonClick(null, button, null);
    }

    private static void clickMacro(TerminalView view, String macro) throws Exception {
        TerminalExtraKeys extraKeys = new TerminalExtraKeys(view);
        ExtraKeyButton button = new ExtraKeyButton(
            new JSONObject("{\"macro\":\"" + macro + "\"}"),
            ExtraKeysConstants.EXTRA_KEY_DISPLAY_MAPS.DEFAULT_CHAR_DISPLAY,
            ExtraKeysConstants.CONTROL_CHARS_ALIASES);
        extraKeys.onExtraKeyButtonClick(null, button, null);
    }

    @Test
    public void ctrlBackspaceRemapsToAltBackspaceForJavaAndGhostty() throws Exception {
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = new Harness(keyEncoding, "ctrl+backspace=alt+backspace");
            harness.tap(KeyEvent.KEYCODE_DEL, CTRL);

            if (keyEncoding) {
                assertPressAndRelease(harness, TerminalKeyEvent.Key.BACKSPACE,
                    TerminalKeyEvent.MOD_ALT);
                Assert.assertTrue("Ghostty remap must not write legacy bytes",
                    harness.writes.isEmpty());
            } else {
                assertBytes(harness.writes, ESC_DEL);
                Assert.assertTrue("Java remap must not reach the key encoder",
                    harness.backend.events.isEmpty());
            }
        }
    }

    @Test
    public void plainBackspaceAndUnmatchedCombosPassThrough() throws Exception {
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = new Harness(keyEncoding, "ctrl+backspace=alt+backspace");

            harness.tap(KeyEvent.KEYCODE_DEL, 0);
            if (keyEncoding) {
                assertPressAndRelease(harness, TerminalKeyEvent.Key.BACKSPACE, 0);
            } else {
                assertBytes(harness.writes, new byte[]{127});
            }

            harness.clearOutput();
            harness.tap(KeyEvent.KEYCODE_DEL, CTRL_SHIFT);
            if (keyEncoding) {
                Assert.assertEquals(2, harness.backend.events.size());
                Assert.assertEquals(TerminalKeyEvent.MOD_CTRL | TerminalKeyEvent.MOD_SHIFT,
                    harness.backend.events.get(0).mods);
            } else {
                assertBytes(harness.writes, new byte[]{8});
            }
        }
    }

    @Test
    public void repeatedKeyRemapLinesRouteAllEntries() throws Exception {
        Harness harness = new Harness(true, null);
        harness.writeRawProperties(
            "  key-remap   = ctrl+backspace=alt+backspace\n"
                + "key-remap : ctrl+shift+c=copy\n"
                + "key-remap=ctrl+shift+v=paste\n");

        harness.tap(KeyEvent.KEYCODE_DEL, CTRL);
        assertPressAndRelease(harness, TerminalKeyEvent.Key.BACKSPACE,
            TerminalKeyEvent.MOD_ALT);

        harness.clearOutput();
        clipboard(harness.activity).setPrimaryClip(ClipData.newPlainText("before", "before"));
        selectText(harness.view, "selected");
        harness.tap(KeyEvent.KEYCODE_C, CTRL_SHIFT);
        Assert.assertEquals("selected", clipboardText(harness));

        harness.clearOutput();
        clipboard(harness.activity).setPrimaryClip(ClipData.newPlainText("paste", "pasted"));
        harness.tap(KeyEvent.KEYCODE_V, CTRL_SHIFT);
        Assert.assertEquals(1, harness.backend.pasteCalls);
        Assert.assertEquals("pasted", harness.backend.pastedText);
        Assert.assertTrue(harness.backend.events.isEmpty());
        Assert.assertTrue(harness.writes.isEmpty());
    }

    @Test
    public void disabledAndAbsentRemapsPassThroughAndReloadLive() throws Exception {
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = new Harness(keyEncoding, null);
            harness.tap(KeyEvent.KEYCODE_DEL, CTRL);
            if (keyEncoding) {
                assertPressAndRelease(harness, TerminalKeyEvent.Key.BACKSPACE,
                    TerminalKeyEvent.MOD_CTRL);
            } else {
                assertBytes(harness.writes, new byte[]{8});
            }

            harness.clearOutput();
            harness.setProperty(TermuxPropertyConstants.KEY_KEY_REMAP,
                "ctrl+backspace=alt+backspace");
            harness.tap(KeyEvent.KEYCODE_DEL, CTRL);
            if (keyEncoding) {
                assertPressAndRelease(harness, TerminalKeyEvent.Key.BACKSPACE,
                    TerminalKeyEvent.MOD_ALT);
            } else {
                assertBytes(harness.writes, ESC_DEL);
            }

            harness.clearOutput();
            harness.setProperty(TermuxPropertyConstants.KEY_KEY_REMAP, "disabled");
            harness.tap(KeyEvent.KEYCODE_DEL, CTRL);
            if (keyEncoding) {
                assertPressAndRelease(harness, TerminalKeyEvent.Key.BACKSPACE,
                    TerminalKeyEvent.MOD_CTRL);
            } else {
                assertBytes(harness.writes, new byte[]{8});
            }
        }
    }

    @Test
    public void extraKeyCtrlBackspaceUsesRemapForJavaAndGhostty() throws Exception {
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = new Harness(keyEncoding, "ctrl+backspace=alt+backspace");
            harness.view.sendExtraKey(KeyEvent.KEYCODE_DEL, CTRL);

            if (keyEncoding) {
                assertPressAndRelease(harness, TerminalKeyEvent.Key.BACKSPACE,
                    TerminalKeyEvent.MOD_ALT);
                Assert.assertTrue(harness.writes.isEmpty());
            } else {
                assertBytes(harness.writes, ESC_DEL);
                Assert.assertTrue(harness.backend.events.isEmpty());
            }

            harness.clearOutput();
            TerminalExtraKeys extraKeys = new TerminalExtraKeys(harness.view);
            ExtraKeyButton button = new ExtraKeyButton(
                new JSONObject("{\"macro\":\"CTRL BKSP\"}"),
                ExtraKeysConstants.EXTRA_KEY_DISPLAY_MAPS.DEFAULT_CHAR_DISPLAY,
                ExtraKeysConstants.CONTROL_CHARS_ALIASES);
            extraKeys.onExtraKeyButtonClick(null, button, null);

            if (keyEncoding) {
                assertPressAndRelease(harness, TerminalKeyEvent.Key.BACKSPACE,
                    TerminalKeyEvent.MOD_ALT);
            } else {
                assertBytes(harness.writes, ESC_DEL);
            }
        }
    }

    @Test
    public void extraKeyPrintableChordsUseRemapForJavaAndGhostty() throws Exception {
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = new Harness(keyEncoding,
                "ctrl+a=alt+b, alt+b=ctrl+e");

            clickMacro(harness.view, "CTRL A");
            if (keyEncoding) {
                Assert.assertEquals(2, harness.backend.events.size());
                TerminalKeyEvent press = harness.backend.events.get(0);
                Assert.assertEquals(TerminalKeyEvent.Key.B, press.key);
                Assert.assertEquals(TerminalKeyEvent.Action.PRESS, press.action);
                Assert.assertEquals(TerminalKeyEvent.MOD_ALT, press.mods);
                Assert.assertArrayEquals(new byte[]{'b'}, press.getUtf8());
                TerminalKeyEvent release = harness.backend.events.get(1);
                Assert.assertEquals(TerminalKeyEvent.Key.B, release.key);
                Assert.assertEquals(TerminalKeyEvent.Action.RELEASE, release.action);
                Assert.assertEquals(TerminalKeyEvent.MOD_ALT, release.mods);
                Assert.assertTrue(harness.writes.isEmpty());
            } else {
                assertBytes(harness.writes, new byte[]{27, 'b'});
                Assert.assertTrue(harness.backend.events.isEmpty());
            }

            harness.clearOutput();
            clickMacro(harness.view, "ALT B");
            if (keyEncoding) {
                Assert.assertEquals(2, harness.backend.events.size());
                TerminalKeyEvent press = harness.backend.events.get(0);
                Assert.assertEquals(TerminalKeyEvent.Key.E, press.key);
                Assert.assertEquals(TerminalKeyEvent.Action.PRESS, press.action);
                Assert.assertEquals(TerminalKeyEvent.MOD_CTRL, press.mods);
                Assert.assertArrayEquals(new byte[]{'e'}, press.getUtf8());
                Assert.assertEquals(TerminalKeyEvent.Action.RELEASE,
                    harness.backend.events.get(1).action);
                Assert.assertTrue(harness.writes.isEmpty());
            } else {
                assertBytes(harness.writes, new byte[]{5});
                Assert.assertTrue(harness.backend.events.isEmpty());
            }
        }
    }

    @Test
    public void extraKeyPlainCharUsesRemapAndUnmatchedPassesThrough() throws Exception {
        Harness harness = new Harness(true, "a=b");
        clickExtraKey(harness.view, "a");
        Assert.assertEquals(2, harness.backend.events.size());
        TerminalKeyEvent press = harness.backend.events.get(0);
        Assert.assertEquals(TerminalKeyEvent.Key.B, press.key);
        Assert.assertEquals(TerminalKeyEvent.Action.PRESS, press.action);
        Assert.assertEquals(0, press.mods);
        Assert.assertArrayEquals(new byte[]{'b'}, press.getUtf8());
        Assert.assertEquals(TerminalKeyEvent.Key.B, harness.backend.events.get(1).key);
        Assert.assertEquals(TerminalKeyEvent.Action.RELEASE,
            harness.backend.events.get(1).action);
        Assert.assertTrue(harness.writes.isEmpty());

        harness.clearOutput();
        clickMacro(harness.view, "a");
        Assert.assertEquals(2, harness.backend.events.size());
        Assert.assertEquals(TerminalKeyEvent.Key.B, harness.backend.events.get(0).key);
        Assert.assertTrue(harness.writes.isEmpty());

        harness.clearOutput();
        clickExtraKey(harness.view, "c");
        Assert.assertTrue(harness.backend.events.isEmpty());
        assertBytes(harness.writes, new byte[]{'c'});
    }

    @Test
    public void extraKeyStickyModifiersUseActionRemaps() throws Exception {
        Harness copy = new Harness(true, "ctrl+shift+c=copy");
        clipboard(copy.activity).setPrimaryClip(ClipData.newPlainText("before", "before"));
        selectText(copy.view, "selected");
        copy.enableExtraKeyModifiers(SpecialButton.CTRL, SpecialButton.SHIFT);
        clickExtraKey(copy.view, "c");
        Assert.assertEquals("selected", clipboardText(copy));
        Assert.assertFalse(copy.view.isSelectingText());
        Assert.assertTrue(copy.backend.events.isEmpty());
        Assert.assertTrue(copy.writes.isEmpty());

        Harness paste = new Harness(true, "ctrl+shift+v=paste");
        clipboard(paste.activity).setPrimaryClip(ClipData.newPlainText("paste", "pasted"));
        paste.enableExtraKeyModifiers(SpecialButton.CTRL, SpecialButton.SHIFT);
        clickExtraKey(paste.view, "v");
        Assert.assertEquals(1, paste.backend.pasteCalls);
        Assert.assertEquals("pasted", paste.backend.pastedText);
        Assert.assertTrue(paste.backend.events.isEmpty());
        Assert.assertTrue(paste.writes.isEmpty());

        Harness alt = new Harness(true, "alt+e=ctrl+escape");
        alt.enableExtraKeyModifiers(SpecialButton.ALT);
        clickExtraKey(alt.view, "e");
        assertPressAndRelease(alt, TerminalKeyEvent.Key.ESCAPE, TerminalKeyEvent.MOD_CTRL);
        Assert.assertFalse(alt.isExtraKeyActive(SpecialButton.ALT));
        Assert.assertTrue(alt.writes.isEmpty());
    }

    @Test
    public void extraKeyShiftTabSendsBackTabForJavaAndGhostty() throws Exception {
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = new Harness(keyEncoding, null);
            harness.enableShiftExtraKey();
            clickExtraKey(harness.view, "TAB");
            if (keyEncoding) {
                assertPressAndRelease(harness, TerminalKeyEvent.Key.TAB, TerminalKeyEvent.MOD_SHIFT);
                Assert.assertTrue(harness.writes.isEmpty());
            } else {
                assertBytes(harness.writes, new byte[]{27, '[', 'Z'});
                Assert.assertTrue(harness.backend.events.isEmpty());
            }
        }
    }

    @Test
    public void extraKeyShiftArrowAndHardwarePathKeepShiftForJavaAndGhostty() throws Exception {
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = new Harness(keyEncoding, null);
            harness.enableShiftExtraKey();
            clickExtraKey(harness.view, "UP");
            if (keyEncoding) {
                assertPressAndRelease(harness, TerminalKeyEvent.Key.ARROW_UP, TerminalKeyEvent.MOD_SHIFT);
            } else {
                assertBytes(harness.writes, new byte[]{27, '[', '1', ';', '2', 'A'});
            }

            harness.clearOutput();
            harness.tap(KeyEvent.KEYCODE_TAB, SHIFT);
            if (keyEncoding) {
                assertPressAndRelease(harness, TerminalKeyEvent.Key.TAB, TerminalKeyEvent.MOD_SHIFT);
            } else {
                assertBytes(harness.writes, new byte[]{27, '[', 'Z'});
            }
        }
    }

    @Test
    public void extraKeyPrintableChordWithoutRemapPassesThroughForJavaAndGhostty() throws Exception {
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = new Harness(keyEncoding, null);
            clickMacro(harness.view, "CTRL A");
            if (keyEncoding) {
                Assert.assertEquals(2, harness.backend.events.size());
                TerminalKeyEvent press = harness.backend.events.get(0);
                Assert.assertEquals(TerminalKeyEvent.Key.A, press.key);
                Assert.assertEquals(TerminalKeyEvent.MOD_CTRL, press.mods);
                Assert.assertTrue(harness.writes.isEmpty());
            } else {
                assertBytes(harness.writes, new byte[]{1});
                Assert.assertTrue(harness.backend.events.isEmpty());
            }
        }
    }

    @Test
    public void remappedPasteAndKeyTargetsStopSelectionWhileCopyKeepsIt() throws Exception {
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness paste = new Harness(keyEncoding, "ctrl+shift+v=paste");
            clipboard(paste.activity).setPrimaryClip(ClipData.newPlainText("paste", "pasted"));
            selectText(paste.view, "selected");
            Assert.assertTrue(paste.view.isSelectingText());
            paste.tap(KeyEvent.KEYCODE_V, CTRL_SHIFT);
            Assert.assertEquals(1, paste.backend.pasteCalls);
            Assert.assertFalse(paste.view.isSelectingText());
            Assert.assertNull(paste.view.getSelectedText());

            Harness keyTarget = new Harness(keyEncoding, "ctrl+backspace=alt+backspace");
            selectText(keyTarget.view, "selected");
            Assert.assertTrue(keyTarget.view.isSelectingText());
            keyTarget.tap(KeyEvent.KEYCODE_DEL, CTRL);
            Assert.assertFalse(keyTarget.view.isSelectingText());
            if (keyEncoding) {
                assertPressAndRelease(keyTarget, TerminalKeyEvent.Key.BACKSPACE,
                    TerminalKeyEvent.MOD_ALT);
            } else {
                assertBytes(keyTarget.writes, ESC_DEL);
            }

            Harness copy = new Harness(keyEncoding, "ctrl+c=copy");
            clipboard(copy.activity).setPrimaryClip(ClipData.newPlainText("before", "before"));
            selectText(copy.view, "selected");
            clickMacro(copy.view, "CTRL C");
            Assert.assertEquals("selected", clipboardText(copy));
            Assert.assertTrue(copy.backend.events.isEmpty());
            Assert.assertTrue(copy.writes.isEmpty());
        }
    }

    @Test
    public void copyActionCopiesSelectionAndNoOpsWithoutSelection() throws Exception {
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = new Harness(keyEncoding, "ctrl+shift+c=copy");
            clipboard(harness.activity).setPrimaryClip(ClipData.newPlainText("before", "before"));
            selectText(harness.view, "selected\ntext");
            Assert.assertEquals("selected\ntext", harness.view.getSelectedText());

            harness.tap(KeyEvent.KEYCODE_C, CTRL_SHIFT);
            Assert.assertEquals("selected\ntext", clipboardText(harness));
            Assert.assertFalse(harness.view.isSelectingText());
            Assert.assertNull(harness.view.getSelectedText());
            Assert.assertTrue(harness.backend.events.isEmpty());
            Assert.assertTrue(harness.writes.isEmpty());

            Harness noSelection = new Harness(keyEncoding, "ctrl+shift+c=copy");
            clipboard(noSelection.activity).setPrimaryClip(ClipData.newPlainText("keep", "keep"));
            Assert.assertNull(noSelection.view.getSelectedText());
            noSelection.tap(KeyEvent.KEYCODE_C, CTRL_SHIFT);
            Assert.assertEquals("keep", clipboardText(noSelection));
            Assert.assertTrue(noSelection.backend.events.isEmpty());
            Assert.assertTrue(noSelection.writes.isEmpty());
        }
    }

    @Test
    public void modifierKeyDownKeepsSelectionUntilRemappedCopyRuns() throws Exception {
        Harness harness = new Harness(true, "ctrl+shift+c=copy");
        clipboard(harness.activity).setPrimaryClip(ClipData.newPlainText("before", "before"));
        selectText(harness.view, "selected");

        harness.keyDown(KeyEvent.KEYCODE_CTRL_LEFT, CTRL);
        Assert.assertTrue(harness.view.isSelectingText());
        Assert.assertEquals("selected", harness.view.getSelectedText());
        harness.keyDown(KeyEvent.KEYCODE_SHIFT_LEFT, CTRL_SHIFT);
        Assert.assertTrue(harness.view.isSelectingText());
        Assert.assertEquals("selected", harness.view.getSelectedText());
        harness.keyUp(KeyEvent.KEYCODE_SHIFT_LEFT, CTRL_SHIFT);
        harness.keyUp(KeyEvent.KEYCODE_CTRL_LEFT, 0);
        Assert.assertTrue(harness.view.isSelectingText());

        harness.clearOutput();
        harness.tap(KeyEvent.KEYCODE_C, CTRL_SHIFT);
        Assert.assertEquals("selected", clipboardText(harness));
        Assert.assertFalse(harness.view.isSelectingText());
        Assert.assertTrue(harness.backend.events.isEmpty());
        Assert.assertTrue(harness.writes.isEmpty());
    }

    @Test
    public void stickyExtraKeyModifiersCopySelectionThroughRemap() throws Exception {
        Harness harness = new Harness(true, "ctrl+shift+c=copy");
        clipboard(harness.activity).setPrimaryClip(ClipData.newPlainText("before", "before"));
        selectText(harness.view, "selected");
        harness.enableExtraKeyModifiers(SpecialButton.CTRL, SpecialButton.SHIFT);

        harness.tap(KeyEvent.KEYCODE_C, 0);
        Assert.assertEquals("selected", clipboardText(harness));
        Assert.assertFalse(harness.view.isSelectingText());
        Assert.assertFalse(harness.isExtraKeyActive(SpecialButton.CTRL));
        Assert.assertFalse(harness.isExtraKeyActive(SpecialButton.SHIFT));
        Assert.assertTrue(harness.backend.events.isEmpty());
        Assert.assertTrue(harness.writes.isEmpty());
    }

    @Test
    public void touchModeLeaveKeepsSelectionForStickyCopyRemap() throws Exception {
        Harness harness = new Harness(true, "ctrl+shift+c=copy");
        clipboard(harness.activity).setPrimaryClip(ClipData.newPlainText("before", "before"));
        TextSelectionCursorController controller = selectText(harness.view, "selected");
        harness.enableExtraKeyModifiers(SpecialButton.CTRL, SpecialButton.SHIFT);

        controller.onTouchModeChanged(false);
        Assert.assertTrue(harness.view.isSelectingText());

        harness.tap(KeyEvent.KEYCODE_C, 0);
        Assert.assertEquals("selected", clipboardText(harness));
        Assert.assertFalse(harness.view.isSelectingText());
        Assert.assertTrue(harness.backend.events.isEmpty());
        Assert.assertTrue(harness.writes.isEmpty());
    }

    @Test
    public void normalKeyDownStillClearsSelection() throws Exception {
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = new Harness(keyEncoding, "ctrl+shift+c=copy");
            selectText(harness.view, "selected");
            harness.tap(KeyEvent.KEYCODE_X, 0);
            Assert.assertFalse(harness.view.isSelectingText());
            Assert.assertNull(harness.view.getSelectedText());
        }
    }

    @Test
    public void pasteActionUsesSessionPastePathAndEnforcesLimits() throws Exception {
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = new Harness(keyEncoding, "ctrl+shift+v=paste");
            clipboard(harness.activity).setPrimaryClip(
                ClipData.newPlainText("paste", "line\ncontrol\u001b"));
            harness.tap(KeyEvent.KEYCODE_V, CTRL_SHIFT);
            Assert.assertEquals(1, harness.backend.pasteCalls);
            Assert.assertEquals("line\ncontrol\u001b", harness.backend.pastedText);
            Assert.assertTrue(harness.backend.events.isEmpty());
            if (keyEncoding) {
                Assert.assertTrue(harness.writes.isEmpty());
            } else {
                Assert.assertFalse("Java paste must write through the legacy output path",
                    harness.writes.isEmpty());
            }

            Harness empty = new Harness(keyEncoding, "ctrl+shift+v=paste");
            clipboard(empty.activity).setPrimaryClip(ClipData.newPlainText("empty", ""));
            empty.tap(KeyEvent.KEYCODE_V, CTRL_SHIFT);
            Assert.assertEquals(0, empty.backend.pasteCalls);

            Harness oversized = new Harness(keyEncoding, "ctrl+shift+v=paste");
            StringBuilder large = new StringBuilder(64 * 1024 + 1);
            for (int i = 0; i < 64 * 1024 + 1; i++) large.append('a');
            clipboard(oversized.activity).setPrimaryClip(
                ClipData.newPlainText("large", large.toString()));
            oversized.tap(KeyEvent.KEYCODE_V, CTRL_SHIFT);
            Assert.assertEquals(0, oversized.backend.pasteCalls);
            Assert.assertTrue(oversized.backend.events.isEmpty());
            Assert.assertTrue(oversized.writes.isEmpty());
        }
    }

    @Test
    public void pasteActionRoutesImageOnlyClipboardToPasteImage() throws Exception {
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = new Harness(keyEncoding, "ctrl+shift+v=paste");
            byte[] png = png(2, 2);
            Uri uri = Uri.parse("content://com.termux.test/image/key-remap");
            Shadows.shadowOf(harness.activity.getContentResolver())
                .registerInputStream(uri, new ByteArrayInputStream(png));
            clipboard(harness.activity).setPrimaryClip(new ClipData("image",
                new String[]{"image/png"}, new ClipData.Item(uri)));
            harness.tap(KeyEvent.KEYCODE_V, CTRL_SHIFT);
            Assert.assertEquals(0, harness.backend.pasteCalls);
            Assert.assertEquals(1, harness.backend.pasteImageCalls);
            Assert.assertArrayEquals(png, harness.backend.pastedImage);
        }
    }

    private static byte[] png(int width, int height) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'}, 0, 8);
        writeInt(out, 13);
        out.write('I');
        out.write('H');
        out.write('D');
        out.write('R');
        writeInt(out, width);
        writeInt(out, height);
        out.write(new byte[]{8, 6, 0, 0, 0}, 0, 5);
        writeInt(out, 0);
        return out.toByteArray();
    }

    private static void writeInt(ByteArrayOutputStream out, int value) {
        out.write((value >>> 24) & 0xFF);
        out.write((value >>> 16) & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
    }

    @Test
    public void remapsDoNotConflictWithSessionShortcuts() throws Exception {
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = new Harness(keyEncoding, null);
            String[][] shortcuts = {
                {TermuxPropertyConstants.KEY_SHORTCUT_CREATE_SESSION, "Ctrl+Shift+T"},
                {TermuxPropertyConstants.KEY_SHORTCUT_NEXT_SESSION, "Ctrl+Shift+N"},
                {TermuxPropertyConstants.KEY_SHORTCUT_PREVIOUS_SESSION, "Ctrl+Shift+P"},
                {TermuxPropertyConstants.KEY_SHORTCUT_RENAME_SESSION, "Ctrl+Shift+R"},
                {TermuxPropertyConstants.KEY_SHORTCUT_SESSION_MANAGER, "Ctrl+Shift+S"},
                {TermuxPropertyConstants.KEY_SHORTCUT_KILL_SESSION, "Ctrl+Shift+Q"},
                {TermuxPropertyConstants.KEY_SHORTCUT_SELECT_SESSION_1, "Ctrl+Shift+1"},
                {TermuxPropertyConstants.KEY_SHORTCUT_SELECT_SESSION_0, "Ctrl+Shift+0"}
            };
            for (String[] shortcut : shortcuts) {
                harness.setProperty(shortcut[0], shortcut[1]);
            }
            harness.setProperty(TermuxPropertyConstants.KEY_KEY_REMAP,
                "ctrl+backspace=alt+backspace,ctrl+shift+c=copy,ctrl+shift+v=paste");

            harness.tap(KeyEvent.KEYCODE_T, CTRL_SHIFT);
            harness.tap(KeyEvent.KEYCODE_N, CTRL_SHIFT);
            harness.tap(KeyEvent.KEYCODE_P, CTRL_SHIFT);
            harness.tap(KeyEvent.KEYCODE_R, CTRL_SHIFT);
            harness.tap(KeyEvent.KEYCODE_S, CTRL_SHIFT);
            harness.tap(KeyEvent.KEYCODE_Q, CTRL_SHIFT);
            harness.tap(KeyEvent.KEYCODE_1, CTRL_SHIFT);
            harness.tap(KeyEvent.KEYCODE_0, CTRL_SHIFT);

            Assert.assertEquals(Collections.singletonList(null), harness.sessionClient.added);
            Assert.assertEquals(Arrays.asList(true, false), harness.sessionClient.switchedDirections);
            Assert.assertTrue(harness.sessionClient.renamed.contains(harness.session));
            Assert.assertTrue(harness.drawer.isDrawerOpen(Gravity.LEFT));
            Assert.assertTrue(harness.sessionClient.killDialogs.contains(harness.session));
            Assert.assertEquals(Arrays.asList(0, 9), harness.sessionClient.switched);
            Assert.assertTrue(harness.backend.events.isEmpty());
            Assert.assertTrue(harness.writes.isEmpty());
        }
    }

    @Test
    public void remapSourceShadowsConfiguredShortcutAndPerformsRemap() throws Exception {
        Harness harness = new Harness(true, null);
        harness.setProperty(TermuxPropertyConstants.KEY_SHORTCUT_CREATE_SESSION, "Ctrl+Shift+T");
        harness.setProperty(TermuxPropertyConstants.KEY_KEY_REMAP,
            "ctrl+shift+t=alt+backspace");
        harness.tap(KeyEvent.KEYCODE_T, CTRL_SHIFT);

        Assert.assertTrue(harness.sessionClient.added.isEmpty());
        assertPressAndRelease(harness, TerminalKeyEvent.Key.BACKSPACE, TerminalKeyEvent.MOD_ALT);
        Assert.assertTrue(harness.writes.isEmpty());
    }

    @Test
    public void remapTargetMatchingShortcutGoesToEncoderNotShortcutHandling() throws Exception {
        Harness harness = new Harness(true, null);
        harness.setProperty(TermuxPropertyConstants.KEY_SHORTCUT_CREATE_SESSION, "Ctrl+Shift+T");
        harness.setProperty(TermuxPropertyConstants.KEY_KEY_REMAP,
            "ctrl+backspace=ctrl+shift+t");
        harness.tap(KeyEvent.KEYCODE_DEL, CTRL);

        Assert.assertTrue(harness.sessionClient.added.isEmpty());
        Assert.assertEquals(2, harness.backend.events.size());
        TerminalKeyEvent press = harness.backend.events.get(0);
        Assert.assertEquals(TerminalKeyEvent.Key.T, press.key);
        Assert.assertEquals(TerminalKeyEvent.Action.PRESS, press.action);
        Assert.assertEquals(TerminalKeyEvent.MOD_CTRL | TerminalKeyEvent.MOD_SHIFT, press.mods);
        TerminalKeyEvent release = harness.backend.events.get(1);
        Assert.assertEquals(TerminalKeyEvent.Key.T, release.key);
        Assert.assertEquals(TerminalKeyEvent.Action.RELEASE, release.action);
        Assert.assertEquals(TerminalKeyEvent.MOD_CTRL | TerminalKeyEvent.MOD_SHIFT, release.mods);
        Assert.assertTrue(harness.writes.isEmpty());
    }

    @Test
    public void matchedActionConsumesKeyUp() throws Exception {
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = new Harness(keyEncoding, "ctrl+shift+c=copy");
            clipboard(harness.activity).setPrimaryClip(ClipData.newPlainText("keep", "keep"));
            KeyEvent down = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN,
                KeyEvent.KEYCODE_C, 0, CTRL_SHIFT);
            KeyEvent up = new KeyEvent(0, 0, KeyEvent.ACTION_UP,
                KeyEvent.KEYCODE_C, 0, CTRL_SHIFT);
            Assert.assertTrue(harness.view.onKeyDown(KeyEvent.KEYCODE_C, down));
            Assert.assertTrue(harness.view.onKeyUp(KeyEvent.KEYCODE_C, up));
            Assert.assertTrue(harness.backend.events.isEmpty());
            Assert.assertTrue(harness.writes.isEmpty());
        }
    }

    @Test
    public void extraKeyMacroStickyModifiersFireShortcutWithAndWithoutRemap() throws Exception {
        for (String keyRemap : new String[]{null, "ctrl+backspace=alt+backspace"}) {
            Harness harness = new Harness(true, keyRemap);
            harness.setProperty(TermuxPropertyConstants.KEY_SHORTCUT_CREATE_SESSION, "Ctrl+Shift+T");
            harness.enableExtraKeyModifiers(SpecialButton.CTRL, SpecialButton.SHIFT);
            clickMacro(harness.view, "t");

            Assert.assertEquals(Collections.singletonList(null), harness.sessionClient.added);
            Assert.assertFalse(harness.isExtraKeyActive(SpecialButton.CTRL));
            Assert.assertFalse(harness.isExtraKeyActive(SpecialButton.SHIFT));
            Assert.assertTrue(harness.writes.isEmpty());
            Assert.assertTrue(harness.backend.events.isEmpty());

            harness.clearOutput();
            clickMacro(harness.view, "t");
            Assert.assertEquals(1, harness.sessionClient.added.size());
            Assert.assertTrue(harness.backend.events.isEmpty());
            assertBytes(harness.writes, new byte[]{'t'});
        }
    }

    @Test
    public void extraKeyCtrlAMacroWithUnrelatedRemapStaysCtrlA() throws Exception {
        Harness harness = new Harness(true, "ctrl+backspace=alt+backspace");
        clickMacro(harness.view, "CTRL A");

        Assert.assertEquals(2, harness.backend.events.size());
        TerminalKeyEvent press = harness.backend.events.get(0);
        Assert.assertEquals(TerminalKeyEvent.Key.A, press.key);
        Assert.assertEquals(TerminalKeyEvent.Action.PRESS, press.action);
        Assert.assertEquals(TerminalKeyEvent.MOD_CTRL, press.mods);
        Assert.assertTrue(harness.writes.isEmpty());
    }

    @Test
    public void extraKeyUppercaseLiteralUsesShiftedRemap() throws Exception {
        Harness shifted = new Harness(true, "shift+a=b");
        clickExtraKey(shifted.view, "A");
        Assert.assertEquals(2, shifted.backend.events.size());
        TerminalKeyEvent press = shifted.backend.events.get(0);
        Assert.assertEquals(TerminalKeyEvent.Key.B, press.key);
        Assert.assertEquals(TerminalKeyEvent.Action.PRESS, press.action);
        Assert.assertEquals(0, press.mods);
        Assert.assertArrayEquals(new byte[]{'b'}, press.getUtf8());
        Assert.assertEquals(TerminalKeyEvent.Action.RELEASE,
            shifted.backend.events.get(1).action);
        Assert.assertTrue(shifted.writes.isEmpty());

        shifted.clearOutput();
        clickMacro(shifted.view, "A");
        Assert.assertEquals(2, shifted.backend.events.size());
        Assert.assertEquals(TerminalKeyEvent.Key.B, shifted.backend.events.get(0).key);
        Assert.assertTrue(shifted.writes.isEmpty());

        Harness unshifted = new Harness(true, "a=b");
        clickExtraKey(unshifted.view, "A");
        Assert.assertTrue(unshifted.backend.events.isEmpty());
        assertBytes(unshifted.writes, new byte[]{'A'});
    }

    @Test
    public void extraKeyStickyModifiersTriggerConfiguredShortcut() throws Exception {
        Harness harness = new Harness(true, null);
        harness.setProperty(TermuxPropertyConstants.KEY_SHORTCUT_CREATE_SESSION, "Ctrl+Shift+T");
        harness.enableExtraKeyModifiers(SpecialButton.CTRL, SpecialButton.SHIFT);
        clickExtraKey(harness.view, "t");

        Assert.assertEquals(Collections.singletonList(null), harness.sessionClient.added);
        Assert.assertFalse(harness.isExtraKeyActive(SpecialButton.CTRL));
        Assert.assertFalse(harness.isExtraKeyActive(SpecialButton.SHIFT));
        Assert.assertTrue(harness.writes.isEmpty());
        Assert.assertTrue(harness.backend.events.isEmpty());
    }

    @Test
    public void handledSessionShortcutConsumesStickyExtraKeyModifiers() throws Exception {
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = new Harness(keyEncoding, null);
            harness.setProperty(TermuxPropertyConstants.KEY_SHORTCUT_CREATE_SESSION, "Ctrl+Shift+T");
            harness.enableExtraKeyModifiers(SpecialButton.CTRL, SpecialButton.SHIFT);
            harness.tap(KeyEvent.KEYCODE_T, 0);

            Assert.assertEquals(Collections.singletonList(null), harness.sessionClient.added);
            Assert.assertFalse(harness.isExtraKeyActive(SpecialButton.CTRL));
            Assert.assertFalse(harness.isExtraKeyActive(SpecialButton.SHIFT));
            Assert.assertTrue(harness.writes.isEmpty());
            Assert.assertTrue(harness.backend.events.isEmpty());

            harness.tap(KeyEvent.KEYCODE_T, 0);
            Assert.assertEquals(1, harness.sessionClient.added.size());
            if (keyEncoding) {
                Assert.assertFalse(harness.backend.events.isEmpty());
            } else {
                Assert.assertFalse(harness.writes.isEmpty());
            }
        }
    }

    @Test
    public void handledSessionManagerKeyConsumesStickyShiftExtraKey() throws Exception {
        Harness harness = new Harness(true, null);
        harness.drawer.openDrawer(Gravity.LEFT);
        Assert.assertTrue(harness.drawer.isDrawerOpen(Gravity.LEFT));
        harness.enableExtraKeyModifiers(SpecialButton.SHIFT);
        harness.tap(KeyEvent.KEYCODE_DPAD_DOWN, 0);

        Assert.assertFalse(harness.isExtraKeyActive(SpecialButton.SHIFT));
        Assert.assertTrue(harness.writes.isEmpty());
        Assert.assertTrue(harness.backend.events.isEmpty());
    }

    @Test
    public void unmatchedCtrlAltLettersReachEncoderWithPressAndRelease() throws Exception {
        Harness harness = new Harness(true, null);
        int[] codes = {KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_B, KeyEvent.KEYCODE_X};
        TerminalKeyEvent.Key[] keys = {TerminalKeyEvent.Key.A, TerminalKeyEvent.Key.B, TerminalKeyEvent.Key.X};
        for (int i = 0; i < codes.length; i++) {
            harness.tap(codes[i], CTRL | ALT);
            Assert.assertEquals(2, harness.backend.events.size());
            TerminalKeyEvent press = harness.backend.events.get(0);
            TerminalKeyEvent release = harness.backend.events.get(1);
            Assert.assertEquals(keys[i], press.key);
            Assert.assertEquals(TerminalKeyEvent.Action.PRESS, press.action);
            Assert.assertEquals(TerminalKeyEvent.MOD_CTRL | TerminalKeyEvent.MOD_ALT, press.mods);
            Assert.assertEquals(keys[i], release.key);
            Assert.assertEquals(TerminalKeyEvent.Action.RELEASE, release.action);
            Assert.assertEquals(press.mods, release.mods);
            harness.clearOutput();
        }
    }

    @Test
    public void ctrlAltShiftNumberStillReachesEncoder() throws Exception {
        Harness harness = new Harness(true, null);
        harness.tap(KeyEvent.KEYCODE_1, CTRL | ALT | KeyEvent.META_SHIFT_ON);

        Assert.assertTrue(harness.sessionClient.switched.isEmpty());
        Assert.assertEquals(2, harness.backend.events.size());
        Assert.assertEquals(TerminalKeyEvent.Action.PRESS, harness.backend.events.get(0).action);
        Assert.assertEquals(TerminalKeyEvent.Action.RELEASE, harness.backend.events.get(1).action);
        Assert.assertEquals(TerminalKeyEvent.MOD_CTRL | TerminalKeyEvent.MOD_ALT | TerminalKeyEvent.MOD_SHIFT,
            harness.backend.events.get(0).mods);
        Assert.assertEquals(harness.backend.events.get(0).mods, harness.backend.events.get(1).mods);
    }

    @Test
    public void disabledHardwareShortcutsForwardKnownChord() throws Exception {
        Harness harness = new Harness(true, null);
        harness.setProperty(TermuxPropertyConstants.KEY_DISABLE_HARDWARE_KEYBOARD_SHORTCUTS, "true");
        harness.tap(KeyEvent.KEYCODE_DPAD_DOWN, CTRL | ALT);

        Assert.assertTrue(harness.sessionClient.switchedDirections.isEmpty());
        assertPressAndRelease(harness, TerminalKeyEvent.Key.ARROW_DOWN,
            TerminalKeyEvent.MOD_CTRL | TerminalKeyEvent.MOD_ALT);
    }

    @Test
    public void handledCtrlAltShortcutConsumesAllStickyExtraKeyModifiers() throws Exception {
        Harness harness = new Harness(true, null);
        harness.enableExtraKeyModifiers(SpecialButton.CTRL, SpecialButton.ALT, SpecialButton.SHIFT);
        harness.tap(KeyEvent.KEYCODE_DPAD_DOWN, CTRL | ALT);

        Assert.assertEquals(Collections.singletonList(true), harness.sessionClient.switchedDirections);
        Assert.assertFalse(harness.isExtraKeyActive(SpecialButton.CTRL));
        Assert.assertFalse(harness.isExtraKeyActive(SpecialButton.ALT));
        Assert.assertFalse(harness.isExtraKeyActive(SpecialButton.SHIFT));
        Assert.assertTrue(harness.writes.isEmpty());
        Assert.assertTrue(harness.backend.events.isEmpty());
    }

    @Test
    public void handledCtrlAltShortcutSwallowsKeyUpForGhostty() throws Exception {
        Harness harness = new Harness(true, null);
        harness.enableExtraKeyModifiers(SpecialButton.CTRL, SpecialButton.ALT, SpecialButton.SHIFT);
        harness.tap(KeyEvent.KEYCODE_DPAD_DOWN, CTRL | ALT);

        Assert.assertEquals(Collections.singletonList(true), harness.sessionClient.switchedDirections);
        Assert.assertFalse(harness.isExtraKeyActive(SpecialButton.CTRL));
        Assert.assertFalse(harness.isExtraKeyActive(SpecialButton.ALT));
        Assert.assertFalse(harness.isExtraKeyActive(SpecialButton.SHIFT));
        Assert.assertTrue(harness.writes.isEmpty());
        Assert.assertTrue(harness.backend.events.isEmpty());
    }

    @Test
    public void escapeInSessionManagerDrawerConsumesStickyExtraKeyModifiers() throws Exception {
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = new Harness(keyEncoding, null);
            harness.drawer.openDrawer(Gravity.LEFT);
            Assert.assertTrue(harness.drawer.isDrawerOpen(Gravity.LEFT));
            harness.enableExtraKeyModifiers(SpecialButton.CTRL, SpecialButton.ALT, SpecialButton.SHIFT);
            harness.tap(KeyEvent.KEYCODE_ESCAPE, 0);

            Assert.assertFalse(harness.drawer.isDrawerOpen(Gravity.LEFT));
            Assert.assertFalse(harness.isExtraKeyActive(SpecialButton.CTRL));
            Assert.assertFalse(harness.isExtraKeyActive(SpecialButton.ALT));
            Assert.assertFalse(harness.isExtraKeyActive(SpecialButton.SHIFT));
            Assert.assertTrue(harness.writes.isEmpty());
            Assert.assertTrue(harness.backend.events.isEmpty());
        }
    }

    @Test
    public void finishedSessionEnterConsumesStickyExtraKeyModifiers() throws Exception {
        for (boolean keyEncoding : new boolean[]{true}) {
            Harness harness = new Harness(keyEncoding, null);
            harness.session.mShellPid = -1;
            harness.enableExtraKeyModifiers(SpecialButton.CTRL, SpecialButton.ALT,
                SpecialButton.SHIFT, SpecialButton.FN);
            harness.tap(KeyEvent.KEYCODE_ENTER, 0);

            Assert.assertTrue(harness.sessionClient.closed.contains(harness.session));
            Assert.assertFalse(harness.isExtraKeyActive(SpecialButton.CTRL));
            Assert.assertFalse(harness.isExtraKeyActive(SpecialButton.ALT));
            Assert.assertFalse(harness.isExtraKeyActive(SpecialButton.SHIFT));
            Assert.assertFalse(harness.isExtraKeyActive(SpecialButton.FN));
            Assert.assertTrue(harness.writes.isEmpty());
            Assert.assertTrue(harness.backend.events.isEmpty());
        }
    }

    @Test
    public void handledShortcutsAndSessionManagerKeysConsumeStickyFnExtraKey() throws Exception {
        Harness shortcut = new Harness(true, null);
        shortcut.setProperty(TermuxPropertyConstants.KEY_SHORTCUT_CREATE_SESSION, "Ctrl+Shift+T");
        shortcut.enableExtraKeyModifiers(SpecialButton.CTRL, SpecialButton.SHIFT, SpecialButton.FN);
        shortcut.tap(KeyEvent.KEYCODE_T, 0);

        Assert.assertEquals(Collections.singletonList(null), shortcut.sessionClient.added);
        Assert.assertFalse(shortcut.isExtraKeyActive(SpecialButton.CTRL));
        Assert.assertFalse(shortcut.isExtraKeyActive(SpecialButton.SHIFT));
        Assert.assertFalse(shortcut.isExtraKeyActive(SpecialButton.FN));
        Assert.assertTrue(shortcut.writes.isEmpty());
        Assert.assertTrue(shortcut.backend.events.isEmpty());

        Harness manager = new Harness(true, null);
        manager.drawer.openDrawer(Gravity.LEFT);
        manager.enableExtraKeyModifiers(SpecialButton.FN);
        manager.tap(KeyEvent.KEYCODE_DPAD_DOWN, 0);

        Assert.assertFalse(manager.isExtraKeyActive(SpecialButton.FN));
        Assert.assertTrue(manager.writes.isEmpty());
        Assert.assertTrue(manager.backend.events.isEmpty());
    }

    @Test
    public void unhandledDrawerCodePointPreservesStickyExtraKeyModifiers() throws Exception {
        for (SpecialButton modifier : new SpecialButton[]{
                SpecialButton.ALT, SpecialButton.SHIFT, SpecialButton.FN}) {
            Harness harness = new Harness(true, null);
            harness.drawer.openDrawer(Gravity.LEFT);
            harness.enableExtraKeyModifiers(modifier);

            Assert.assertFalse(harness.viewClient.onCodePoint('x', false, false, harness.session));
            Assert.assertTrue(harness.isExtraKeyActive(modifier));
            Assert.assertTrue(harness.drawer.isDrawerOpen(Gravity.LEFT));
            Assert.assertTrue(harness.writes.isEmpty());
            Assert.assertTrue(harness.backend.events.isEmpty());
        }
    }

    @Test
    public void remapLookupConsumesStickyModifiersOnlyForMatches() throws Exception {
        java.lang.reflect.Method find = TerminalView.class.getDeclaredMethod(
            "findKeyRemap", int.class, KeyEvent.class);
        find.setAccessible(true);
        SpecialButton[] buttons = {SpecialButton.CTRL, SpecialButton.ALT, SpecialButton.SHIFT};
        String[] names = {"ctrl", "alt", "shift"};
        for (int i = 0; i < buttons.length; i++) {
            for (int action : new int[]{KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
                Harness harness = new Harness(true, names[i] + "+a=b");
                harness.enableExtraKeyModifiers(buttons[i]);
                KeyEvent unmatched = new KeyEvent(0, 0, action, KeyEvent.KEYCODE_T, 0, 0);
                Assert.assertNull(find.invoke(harness.view, KeyEvent.KEYCODE_T, unmatched));
                Assert.assertTrue(harness.isExtraKeyActive(buttons[i]));
                KeyEvent matched = new KeyEvent(0, 0, action, KeyEvent.KEYCODE_A, 0, 0);
                Assert.assertNotNull(find.invoke(harness.view, KeyEvent.KEYCODE_A, matched));
                Assert.assertFalse(harness.isExtraKeyActive(buttons[i]));
            }
        }
    }

    @Test
    public void unmatchedModifierAndSuperEventsPreserveStickyAltDuringLookup() throws Exception {
        Harness harness = new Harness(true, "alt+a=b");
        harness.enableExtraKeyModifiers(SpecialButton.ALT);
        java.lang.reflect.Method find = TerminalView.class.getDeclaredMethod(
            "findKeyRemap", int.class, KeyEvent.class);
        find.setAccessible(true);
        KeyEvent modifier = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, 0, 0);
        Assert.assertNull(find.invoke(harness.view, KeyEvent.KEYCODE_SHIFT_LEFT, modifier));
        Assert.assertTrue(harness.isExtraKeyActive(SpecialButton.ALT));
        KeyEvent superKey = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, 0, KeyEvent.META_META_ON);
        Assert.assertNull(find.invoke(harness.view, KeyEvent.KEYCODE_A, superKey));
        Assert.assertTrue(harness.isExtraKeyActive(SpecialButton.ALT));
    }

    @Test
    public void matchedRemapConsumesAllStickyModifiers() throws Exception {
        Harness harness = new Harness(true, "ctrl+alt+shift+a=b");
        harness.enableExtraKeyModifiers(SpecialButton.CTRL, SpecialButton.ALT, SpecialButton.SHIFT);
        harness.keyDown(KeyEvent.KEYCODE_A, 0);
        Assert.assertEquals(TerminalKeyEvent.Key.B, harness.backend.events.get(0).key);
        for (SpecialButton modifier : new SpecialButton[]{SpecialButton.CTRL, SpecialButton.ALT, SpecialButton.SHIFT}) {
            Assert.assertFalse(harness.isExtraKeyActive(modifier));
        }
    }

    @Test
    public void unmatchedRemapPreservesPhysicalAltForKeyEvent() throws Exception {
        Harness harness = new Harness(true, "ctrl+a=b");
        harness.keyDown(KeyEvent.KEYCODE_T, ALT);
        Assert.assertEquals(1, harness.backend.events.size());
        Assert.assertEquals(TerminalKeyEvent.Key.T, harness.backend.events.get(0).key);
        Assert.assertEquals(TerminalKeyEvent.MOD_ALT, harness.backend.events.get(0).mods);
    }

    @Test
    public void physicalAndStickyModifiersAreConsumedTogether() throws Exception {
        SpecialButton[] buttons = {SpecialButton.CTRL, SpecialButton.ALT, SpecialButton.SHIFT};
        int[] metaStates = {CTRL, ALT, SHIFT};
        int[] mods = {TerminalKeyEvent.MOD_CTRL, TerminalKeyEvent.MOD_ALT, TerminalKeyEvent.MOD_SHIFT};
        for (int i = 0; i < buttons.length; i++) {
            Harness harness = new Harness(true, "ctrl+a=b");
            harness.enableExtraKeyModifiers(buttons[i]);
            harness.keyDown(KeyEvent.KEYCODE_T, metaStates[i]);
            Assert.assertEquals(mods[i], harness.backend.events.get(0).mods);
            Assert.assertFalse(harness.isExtraKeyActive(buttons[i]));
            harness.keyDown(KeyEvent.KEYCODE_X, 0);
            Assert.assertEquals(0, harness.backend.events.get(1).mods);
        }
    }

    @Test
    public void extraKeyChordConsumesOverlappingModifiersAndEncodesStickyModifiers() throws Exception {
        SpecialButton[] buttons = {SpecialButton.CTRL, SpecialButton.ALT, SpecialButton.SHIFT};
        int[] metaStates = {CTRL, ALT, SHIFT};
        int[] mods = {TerminalKeyEvent.MOD_CTRL, TerminalKeyEvent.MOD_ALT, TerminalKeyEvent.MOD_SHIFT};
        for (int i = 0; i < buttons.length; i++) {
            for (int meta : new int[]{0, metaStates[i]}) {
                Harness harness = new Harness(true, "ctrl+a=b");
                harness.enableExtraKeyModifiers(buttons[i]);
                harness.view.sendExtraKey(KeyEvent.KEYCODE_T, meta);
                Assert.assertEquals(mods[i], harness.backend.events.get(0).mods);
                Assert.assertFalse(harness.isExtraKeyActive(buttons[i]));
            }
        }
    }

    @Test
    public void shortcutConsumesOverlappingPhysicalAndStickyModifiers() throws Exception {
        Harness harness = new Harness(true, null);
        harness.setProperty(TermuxPropertyConstants.KEY_SHORTCUT_CREATE_SESSION, "Ctrl+Shift+T");
        harness.enableExtraKeyModifiers(SpecialButton.CTRL, SpecialButton.SHIFT);
        harness.keyDown(KeyEvent.KEYCODE_T, CTRL_SHIFT);
        Assert.assertEquals(Collections.singletonList(null), harness.sessionClient.added);
        Assert.assertFalse(harness.isExtraKeyActive(SpecialButton.CTRL));
        Assert.assertFalse(harness.isExtraKeyActive(SpecialButton.SHIFT));
    }

    @Test
    public void inputCodePointConsumesOverlappingControlAndAlt() throws Exception {
        Harness harness = new Harness(true, null);
        harness.enableExtraKeyModifiers(SpecialButton.CTRL, SpecialButton.ALT);
        harness.view.inputCodePoint(0, 'x', true, true);
        Assert.assertFalse(harness.isExtraKeyActive(SpecialButton.CTRL));
        Assert.assertFalse(harness.isExtraKeyActive(SpecialButton.ALT));
        Assert.assertEquals(TerminalKeyEvent.MOD_CTRL | TerminalKeyEvent.MOD_ALT, harness.backend.events.get(0).mods);
    }

    @Test
    public void unmatchedRemapPreservesStickyModifiersThroughRepeatAndRelease() throws Exception {
        SpecialButton[] buttons = {SpecialButton.CTRL, SpecialButton.ALT, SpecialButton.SHIFT};
        int[] mods = {TerminalKeyEvent.MOD_CTRL, TerminalKeyEvent.MOD_ALT, TerminalKeyEvent.MOD_SHIFT};
        for (int i = 0; i < buttons.length; i++) {
            Harness harness = new Harness(true, "ctrl+a=b");
            harness.enableExtraKeyModifiers(buttons[i]);
            harness.keyDown(KeyEvent.KEYCODE_T, 0);
            Assert.assertFalse(harness.isExtraKeyActive(buttons[i]));
            KeyEvent repeat = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_T, 1, 0);
            Assert.assertTrue(harness.view.onKeyDown(KeyEvent.KEYCODE_T, repeat));
            harness.keyUp(KeyEvent.KEYCODE_T, 0);
            Assert.assertEquals(3, harness.backend.events.size());
            TerminalKeyEvent.Action[] actions = {TerminalKeyEvent.Action.PRESS,
                TerminalKeyEvent.Action.REPEAT, TerminalKeyEvent.Action.RELEASE};
            for (int j = 0; j < actions.length; j++) {
                Assert.assertEquals(TerminalKeyEvent.Key.T, harness.backend.events.get(j).key);
                Assert.assertEquals(actions[j], harness.backend.events.get(j).action);
                Assert.assertEquals(mods[i], harness.backend.events.get(j).mods);
            }
        }
    }

    @Test
    public void virtualControlReleaseDoesNotPersistButLatchedModifiersDo() throws Exception {
        SpecialButton[] buttons = {null, SpecialButton.CTRL, SpecialButton.ALT};
        int[] stickyMods = {0, TerminalKeyEvent.MOD_CTRL, TerminalKeyEvent.MOD_ALT};
        for (int i = 0; i < buttons.length; i++) {
            Harness harness = new Harness(true, null);
            harness.keyDown(KeyEvent.KEYCODE_VOLUME_DOWN, 0);
            if (buttons[i] != null) harness.enableExtraKeyModifiers(buttons[i]);
            harness.keyDown(KeyEvent.KEYCODE_T, 0);
            KeyEvent repeat = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_T, 1, 0);
            Assert.assertTrue(harness.view.onKeyDown(KeyEvent.KEYCODE_T, repeat));
            harness.keyUp(KeyEvent.KEYCODE_VOLUME_DOWN, 0);
            Assert.assertTrue(harness.view.onKeyDown(KeyEvent.KEYCODE_T, repeat));
            harness.keyUp(KeyEvent.KEYCODE_T, 0);
            Assert.assertEquals(4, harness.backend.events.size());
            TerminalKeyEvent.Action[] actions = {TerminalKeyEvent.Action.PRESS, TerminalKeyEvent.Action.REPEAT,
                TerminalKeyEvent.Action.REPEAT, TerminalKeyEvent.Action.RELEASE};
            for (int j = 0; j < actions.length; j++) {
                TerminalKeyEvent event = harness.backend.events.get(j);
                Assert.assertEquals(TerminalKeyEvent.Key.T, event.key);
                Assert.assertEquals(actions[j], event.action);
                Assert.assertEquals(stickyMods[i] | (j < 2 ? TerminalKeyEvent.MOD_CTRL : 0), event.mods);
            }
        }
    }

    @Test
    public void overlappingStickyKeysKeepTheirOwnModifiers() throws Exception {
        Harness harness = new Harness(true, "ctrl+a=b");
        harness.enableExtraKeyModifiers(SpecialButton.ALT);
        harness.keyDown(KeyEvent.KEYCODE_T, 0);
        harness.enableExtraKeyModifiers(SpecialButton.SHIFT);
        harness.keyDown(KeyEvent.KEYCODE_U, 0);
        harness.keyUp(KeyEvent.KEYCODE_T, 0);
        harness.keyUp(KeyEvent.KEYCODE_U, 0);
        Assert.assertEquals(4, harness.backend.events.size());
        Assert.assertEquals(TerminalKeyEvent.MOD_ALT, harness.backend.events.get(2).mods);
        Assert.assertEquals(TerminalKeyEvent.MOD_SHIFT, harness.backend.events.get(3).mods);
    }

    @Test
    public void activeStickyKeyRepeatDoesNotTriggerNewRemapOrConsumeNextStickyKey() throws Exception {
        Harness harness = new Harness(true, "ctrl+t=a");
        harness.enableExtraKeyModifiers(SpecialButton.ALT);
        harness.keyDown(KeyEvent.KEYCODE_T, 0);
        harness.enableExtraKeyModifiers(SpecialButton.CTRL);
        KeyEvent repeat = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_T, 1, 0);
        Assert.assertTrue(harness.view.onKeyDown(KeyEvent.KEYCODE_T, repeat));
        harness.keyUp(KeyEvent.KEYCODE_T, 0);
        Assert.assertTrue(harness.isExtraKeyActive(SpecialButton.CTRL));
        Assert.assertEquals(3, harness.backend.events.size());
        for (TerminalKeyEvent event : harness.backend.events) {
            Assert.assertEquals(TerminalKeyEvent.Key.T, event.key);
            Assert.assertEquals(TerminalKeyEvent.MOD_ALT, event.mods);
        }
    }

    @Test
    public void stickyKeyStateClearsWhenWindowLosesFocus() throws Exception {
        Harness harness = new Harness(true, "ctrl+a=b");
        harness.enableExtraKeyModifiers(SpecialButton.ALT);
        harness.keyDown(KeyEvent.KEYCODE_T, 0);
        harness.view.onWindowFocusChanged(false);
        harness.keyUp(KeyEvent.KEYCODE_T, 0);
        Assert.assertEquals(0, harness.backend.events.get(1).mods);
    }

}