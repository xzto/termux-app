package com.termux.app.terminal;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.os.Looper;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.FrameLayout;
import android.widget.ListView;
import android.widget.TextView;

import androidx.drawerlayout.widget.DrawerLayout;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.TermuxService;
import com.termux.app.terminal.io.KeyboardShortcut;
import com.termux.shared.shell.command.ExecutionCommand;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.shared.termux.settings.properties.TermuxSharedProperties;
import com.termux.shared.termux.shell.TermuxShellManager;
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.termux.terminal.TerminalProgress;
import com.termux.terminal.TerminalSession;
import com.termux.view.TerminalView;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowAlertDialog;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(shadows = {TermuxTerminalViewClientSessionManagerTest.RecordingOsKillShadow.class})
public class TermuxTerminalViewClientSessionManagerTest {

    @Implements(Os.class)
    public static class RecordingOsKillShadow {
        static int lastKilledPid = -1;
        static int lastKilledSignal = -1;

        static void reset() {
            lastKilledPid = -1;
            lastKilledSignal = -1;
        }

        @Implementation
        protected static void kill(int pid, int signal) throws ErrnoException {
            lastKilledPid = pid;
            lastKilledSignal = signal;
        }
    }

    private static final int CTRL_SHIFT = KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON
        | KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON;

    private static final class RecordingSessionClient extends TermuxTerminalSessionActivityClient {
        final List<Integer> switched = new ArrayList<>();
        final List<Boolean> switchedDirections = new ArrayList<>();
        final List<TerminalSession> closed = new ArrayList<>();
        final List<String> added = new ArrayList<>();
        final List<TerminalSession> renamed = new ArrayList<>();
        final List<TerminalProgress> progress = new ArrayList<>();

        RecordingSessionClient(TermuxActivity activity) {
            super(activity);
        }

        @Override
        public void switchToSession(int index) {
            switched.add(index);
        }

        @Override
        public void switchToSession(boolean forward) {
            switchedDirections.add(forward);
        }

        @Override
        public void closeSession(TerminalSession session) {
            closed.add(session);
        }

        @Override
        public void addNewSession(boolean isFailSafe, String sessionName) {
            added.add(sessionName);
        }

        @Override
        public void renameSession(TerminalSession sessionToRename) {
            renamed.add(sessionToRename);
        }

        @Override
        public void onProgressChanged(TerminalSession changedSession) {
            progress.add(changedSession.getProgress());
        }
    }

    private static final class Harness {
        final TermuxActivity activity;
        final DrawerLayout drawer;
        final ListView listView;
        final RecordingSessionClient sessionClient;
        final TermuxTerminalViewClient client;

        Harness(TermuxActivity activity, DrawerLayout drawer, ListView listView,
                RecordingSessionClient sessionClient, TermuxTerminalViewClient client) {
            this.activity = activity;
            this.drawer = drawer;
            this.listView = listView;
            this.sessionClient = sessionClient;
            this.client = client;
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
        shortcuts.add(new KeyboardShortcut('s', true, TermuxPropertyConstants.ACTION_SHORTCUT_SESSION_MANAGER));
        shortcuts.add(new KeyboardShortcut('q', true, TermuxPropertyConstants.ACTION_SHORTCUT_KILL_SESSION));
        shortcuts.add(new KeyboardShortcut('n', true, TermuxPropertyConstants.ACTION_SHORTCUT_NEXT_SESSION));
        return shortcuts;
    }

    private static Harness createHarness(int sessionCount) throws Exception {
        return createHarness(sessionCount, configuredSessionShortcuts());
    }

    private static Harness createHarness(int sessionCount, List<KeyboardShortcut> shortcuts) throws Exception {
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        Context context = activity;
        DrawerLayout drawer = new DrawerLayout(context);
        drawer.setId(R.id.drawer_layout);
        FrameLayout content = new FrameLayout(context);
        ListView listView = new ListView(context);
        listView.setId(R.id.terminal_sessions_list);
        listView.setChoiceMode(ListView.CHOICE_MODE_SINGLE);
        List<String> items = new ArrayList<>();
        for (int i = 0; i < sessionCount; i++) items.add("session " + (i + 1));
        listView.setAdapter(new ArrayAdapter<>(context, android.R.layout.simple_list_item_1, items));
        content.addView(listView, new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        DrawerLayout.LayoutParams layoutParams = new DrawerLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        layoutParams.gravity = Gravity.LEFT;
        drawer.addView(content, layoutParams);
        activity.setContentView(drawer);

        Field propertiesField = TermuxActivity.class.getDeclaredField("mProperties");
        propertiesField.setAccessible(true);
        propertiesField.set(activity, TermuxAppSharedProperties.init(activity));

        RecordingSessionClient sessionClient = new RecordingSessionClient(activity);
        TermuxTerminalViewClient client = new TermuxTerminalViewClient(activity, sessionClient);
        setField(TermuxActivity.class, activity, "mTermuxTerminalViewClient", client);
        Field shortcutsField = TermuxTerminalViewClient.class.getDeclaredField("mSessionShortcuts");
        shortcutsField.setAccessible(true);
        shortcutsField.set(client, shortcuts);
        return new Harness(activity, drawer, listView, sessionClient, client);
    }

    private static KeyEvent keyDown(int keyCode, int metaState) {
        return new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, keyCode, 0, metaState);
    }

    private static KeyEvent keyUp(int keyCode, int metaState) {
        return new KeyEvent(0, 0, KeyEvent.ACTION_UP, keyCode, 0, metaState);
    }

    private static void setField(Class<?> clazz, Object target, String name, Object value) throws Exception {
        Field field = clazz.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static TermuxService attachService(Harness harness, List<TerminalSession> sessions) throws Exception {
        TermuxService service = Robolectric.buildService(TermuxService.class).get();
        TermuxShellManager shellManager = new TermuxShellManager(harness.activity);
        setField(TermuxService.class, service, "mShellManager", shellManager);
        setField(TermuxActivity.class, harness.activity, "mTermuxService", service);
        for (TerminalSession session : sessions) {
            ExecutionCommand command = new ExecutionCommand(1, "/system/bin/sh", new String[0], null, "/",
                "terminal-session", false);
            Constructor<TermuxSession> constructor = TermuxSession.class.getDeclaredConstructor(
                TerminalSession.class, ExecutionCommand.class, TermuxSession.TermuxSessionClient.class, boolean.class);
            constructor.setAccessible(true);
            shellManager.mTermuxSessions.add(constructor.newInstance(session, command, service, false));
        }
        return service;
    }

    private static void setRunning(TerminalSession session, int pid) throws Exception {
        Field pidField = TerminalSession.class.getDeclaredField("mShellPid");
        pidField.setAccessible(true);
        pidField.set(session, pid);
        Field reapedField = TerminalSession.class.getDeclaredField("mReaped");
        reapedField.setAccessible(true);
        reapedField.set(session, false);
    }

    private static void setProgress(TerminalSession session, TerminalProgress progress) throws Exception {
        Field progressField = TerminalSession.class.getDeclaredField("mProgress");
        progressField.setAccessible(true);
        progressField.set(session, progress);
    }

    private static void attachCurrentSession(Harness harness, TerminalSession session) throws Exception {
        TerminalView terminalView = new TerminalView(harness.activity, null);
        Field sessionField = TerminalView.class.getDeclaredField("mTermSession");
        sessionField.setAccessible(true);
        sessionField.set(terminalView, session);
        Field terminalViewField = TermuxActivity.class.getDeclaredField("mTerminalView");
        terminalViewField.setAccessible(true);
        terminalViewField.set(harness.activity, terminalView);
    }

    private static TerminalSession unstartedSession(Harness harness, String name) {
        TerminalSession session = new TerminalSession("/system/bin/sh", "/",
            new String[]{"/system/bin/sh"}, new String[0], 10, harness.sessionClient);
        session.mSessionName = name;
        return session;
    }

    @Test
    public void sessionManagerShortcutOpensDrawer() throws Exception {
        Harness harness = createHarness(3);
        KeyEvent event = keyDown(KeyEvent.KEYCODE_S, CTRL_SHIFT);

        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_S, event, null));
        Assert.assertTrue(harness.drawer.isDrawerOpen(Gravity.LEFT));
    }

    @Test
    public void escapeClosesOpenDrawerAndPassesThroughWhenClosed() throws Exception {
        Harness harness = createHarness(3);
        harness.drawer.openDrawer(Gravity.LEFT);
        Assert.assertTrue(harness.drawer.isDrawerOpen(Gravity.LEFT));

        Assert.assertTrue(harness.client.onCodePoint(27, false, null));
        Assert.assertFalse(harness.drawer.isDrawerOpen(Gravity.LEFT));

        Assert.assertFalse(harness.client.onCodePoint(27, false, null));
    }

    @Test
    public void drawerNavigationKeysMoveHighlightAndPassThroughWhenClosed() throws Exception {
        Harness harness = createHarness(3);
        harness.drawer.openDrawer(Gravity.LEFT);
        harness.listView.setItemChecked(0, true);

        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_DPAD_DOWN, keyDown(KeyEvent.KEYCODE_DPAD_DOWN, 0), null));
        Assert.assertEquals(1, harness.listView.getCheckedItemPosition());
        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_DPAD_UP, keyDown(KeyEvent.KEYCODE_DPAD_UP, 0), null));
        Assert.assertEquals(0, harness.listView.getCheckedItemPosition());
        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_DPAD_UP, keyDown(KeyEvent.KEYCODE_DPAD_UP, 0), null));
        Assert.assertEquals(0, harness.listView.getCheckedItemPosition());

        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_MOVE_END, keyDown(KeyEvent.KEYCODE_MOVE_END, 0), null));
        Assert.assertEquals(2, harness.listView.getCheckedItemPosition());
        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_PAGE_UP, keyDown(KeyEvent.KEYCODE_PAGE_UP, 0), null));
        Assert.assertTrue(harness.listView.getCheckedItemPosition() < 2);
        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_MOVE_HOME, keyDown(KeyEvent.KEYCODE_MOVE_HOME, 0), null));
        Assert.assertEquals(0, harness.listView.getCheckedItemPosition());

        harness.drawer.closeDrawer(Gravity.LEFT);
        int keyCode = KeyEvent.KEYCODE_DPAD_DOWN;
        KeyEvent event = keyDown(keyCode, 0);
        Assert.assertFalse(harness.client.onKeyDown(keyCode, event, null));
        Assert.assertEquals(0, harness.listView.getCheckedItemPosition());
    }

    @Test
    public void enterActivatesHighlightedSessionAndClosesDrawer() throws Exception {
        Harness harness = createHarness(3);
        harness.drawer.openDrawer(Gravity.LEFT);
        harness.listView.setItemChecked(1, true);

        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_ENTER, keyDown(KeyEvent.KEYCODE_ENTER, 0), null));
        Assert.assertEquals(Collections.singletonList(1), harness.sessionClient.switched);
        Assert.assertFalse(harness.drawer.isDrawerOpen(Gravity.LEFT));
    }

    @Test
    public void plainNumberSelectsSessionAndClosesDrawerOnlyWhileOpen() throws Exception {
        Harness harness = createHarness(3);
        harness.drawer.openDrawer(Gravity.LEFT);

        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_2, keyDown(KeyEvent.KEYCODE_2, 0), null));
        Assert.assertEquals(Collections.singletonList(1), harness.sessionClient.switched);
        Assert.assertFalse(harness.drawer.isDrawerOpen(Gravity.LEFT));

        KeyEvent closedEvent = keyDown(KeyEvent.KEYCODE_2, 0);
        Assert.assertFalse(harness.client.onKeyDown(KeyEvent.KEYCODE_2, closedEvent, null));
        Assert.assertEquals(1, harness.sessionClient.switched.size());
        Assert.assertFalse(harness.client.onCodePoint('2', false, null));

        harness.drawer.openDrawer(Gravity.LEFT);
        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_8, keyDown(KeyEvent.KEYCODE_8, 0), null));
        Assert.assertEquals(1, harness.sessionClient.switched.size());
        Assert.assertFalse(harness.drawer.isDrawerOpen(Gravity.LEFT));
    }

    @Test
    public void onCodePointNumberAndEnterRespectDrawerState() throws Exception {
        Harness harness = createHarness(3);
        Assert.assertFalse(harness.client.onCodePoint('2', false, null));
        Assert.assertFalse(harness.client.onCodePoint('\r', false, null));
        Assert.assertTrue(harness.sessionClient.switched.isEmpty());

        harness.drawer.openDrawer(Gravity.LEFT);
        harness.listView.setItemChecked(2, true);
        Assert.assertTrue(harness.client.onCodePoint('\r', false, null));
        Assert.assertEquals(Collections.singletonList(2), harness.sessionClient.switched);
        Assert.assertFalse(harness.drawer.isDrawerOpen(Gravity.LEFT));

        harness.drawer.openDrawer(Gravity.LEFT);
        Assert.assertTrue(harness.client.onCodePoint('3', false, null));
        Assert.assertEquals(Arrays.asList(2, 2), harness.sessionClient.switched);
        Assert.assertFalse(harness.drawer.isDrawerOpen(Gravity.LEFT));
    }

    @Test
    public void ctrlShiftDigitsNineAndZeroAndNumpadSelectSessionsAndConsume() throws Exception {
        Harness harness = createHarness(10);
        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_9, keyDown(KeyEvent.KEYCODE_9, CTRL_SHIFT), null));
        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_0, keyDown(KeyEvent.KEYCODE_0, CTRL_SHIFT), null));
        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_NUMPAD_9, keyDown(KeyEvent.KEYCODE_NUMPAD_9, CTRL_SHIFT), null));
        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_NUMPAD_0, keyDown(KeyEvent.KEYCODE_NUMPAD_0, CTRL_SHIFT), null));
        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_NUMPAD_1, keyDown(KeyEvent.KEYCODE_NUMPAD_1, CTRL_SHIFT), null));
        Assert.assertEquals(Arrays.asList(8, 9, 8, 9, 0), harness.sessionClient.switched);

        Assert.assertFalse(harness.client.onKeyDown(KeyEvent.KEYCODE_0, keyDown(KeyEvent.KEYCODE_0, KeyEvent.META_CTRL_ON), null));
        Assert.assertFalse(harness.client.onKeyDown(KeyEvent.KEYCODE_9, keyDown(KeyEvent.KEYCODE_9, KeyEvent.META_SHIFT_ON), null));
        Assert.assertEquals(5, harness.sessionClient.switched.size());
    }

    @Test
    public void disabledNumberShortcutPassesThroughAndDoesNotConsumeKeyUp() throws Exception {
        Harness harness = createHarness(10, Collections.singletonList(
            new KeyboardShortcut('q', true, TermuxPropertyConstants.ACTION_SHORTCUT_KILL_SESSION)));

        Assert.assertFalse(harness.client.onKeyDown(KeyEvent.KEYCODE_1, keyDown(KeyEvent.KEYCODE_1, CTRL_SHIFT), null));
        Assert.assertFalse(harness.client.onKeyDown(KeyEvent.KEYCODE_0, keyDown(KeyEvent.KEYCODE_0, CTRL_SHIFT), null));
        Assert.assertFalse(harness.client.onKeyUp(KeyEvent.KEYCODE_1, keyUp(KeyEvent.KEYCODE_1, CTRL_SHIFT)));
        Assert.assertFalse(harness.client.onCodePoint('!', true, null));
        Assert.assertFalse(harness.client.onCodePoint(')', true, null));
        Assert.assertTrue(harness.sessionClient.switched.isEmpty());
    }

    @Test
    public void reboundNumberShortcutUsesConfiguredKeyAndOldDigitPassesThrough() throws Exception {
        List<KeyboardShortcut> shortcuts = configuredSessionShortcuts();
        shortcuts.remove(0); // Configured Ctrl+Shift+1 binding.
        shortcuts.add(new KeyboardShortcut('z', true, TermuxPropertyConstants.ACTION_SHORTCUT_SELECT_SESSION_1));
        Harness harness = createHarness(10, shortcuts);

        Assert.assertFalse(harness.client.onKeyDown(KeyEvent.KEYCODE_1, keyDown(KeyEvent.KEYCODE_1, CTRL_SHIFT), null));
        Assert.assertTrue(harness.sessionClient.switched.isEmpty());

        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_Z, keyDown(KeyEvent.KEYCODE_Z, CTRL_SHIFT), null));
        Assert.assertEquals(Collections.singletonList(0), harness.sessionClient.switched);
        Assert.assertFalse(harness.client.onKeyDown(KeyEvent.KEYCODE_Z, keyDown(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON), null));
        Assert.assertEquals(1, harness.sessionClient.switched.size());
    }

    @Test
    public void disabledNumberConfigDoesNotBreakPanelPlainNumbers() throws Exception {
        Harness harness = createHarness(10, Collections.emptyList());

        harness.drawer.openDrawer(Gravity.LEFT);
        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_0, keyDown(KeyEvent.KEYCODE_0, 0), null));
        Assert.assertEquals(Collections.singletonList(9), harness.sessionClient.switched);
        Assert.assertFalse(harness.drawer.isDrawerOpen(Gravity.LEFT));

        harness.drawer.openDrawer(Gravity.LEFT);
        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_9, keyDown(KeyEvent.KEYCODE_9, 0), null));
        Assert.assertEquals(Arrays.asList(9, 8), harness.sessionClient.switched);

        harness.drawer.openDrawer(Gravity.LEFT);
        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_NUMPAD_0, keyDown(KeyEvent.KEYCODE_NUMPAD_0, 0), null));
        Assert.assertEquals(Arrays.asList(9, 8, 9), harness.sessionClient.switched);

        harness.drawer.openDrawer(Gravity.LEFT);
        Assert.assertTrue(harness.client.onCodePoint('0', false, null));
        Assert.assertEquals(Arrays.asList(9, 8, 9, 9), harness.sessionClient.switched);

        harness.drawer.openDrawer(Gravity.LEFT);
        Assert.assertTrue(harness.client.onCodePoint('9', false, null));
        Assert.assertEquals(Arrays.asList(9, 8, 9, 9, 8), harness.sessionClient.switched);
    }

    @Test
    public void configuredCtrlShiftDigitsSwitchAndConsume() throws Exception {
        Harness harness = createHarness(3);
        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_1, keyDown(KeyEvent.KEYCODE_1, CTRL_SHIFT), null));
        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_3, keyDown(KeyEvent.KEYCODE_3, CTRL_SHIFT), null));
        Assert.assertEquals(Arrays.asList(0, 2), harness.sessionClient.switched);

        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_8, keyDown(KeyEvent.KEYCODE_8, CTRL_SHIFT), null));
        Assert.assertEquals(Arrays.asList(0, 2, 7), harness.sessionClient.switched);

        Assert.assertFalse(harness.client.onKeyDown(KeyEvent.KEYCODE_1, keyDown(KeyEvent.KEYCODE_1, KeyEvent.META_CTRL_ON), null));
        Assert.assertFalse(harness.client.onKeyDown(KeyEvent.KEYCODE_W, keyDown(KeyEvent.KEYCODE_W, CTRL_SHIFT), null));
        Assert.assertEquals(3, harness.sessionClient.switched.size());
    }

    @Test
    public void onCodePointCtrlShiftDigitFallback() throws Exception {
        Harness harness = createHarness(10);
        Assert.assertFalse(harness.client.onCodePoint('1', true, null));
        Assert.assertTrue(harness.client.onCodePoint('!', true, null));
        Assert.assertTrue(harness.client.onCodePoint('@', true, null));
        Assert.assertTrue(harness.client.onCodePoint('(', true, null));
        Assert.assertTrue(harness.client.onCodePoint(')', true, null));
        Assert.assertEquals(Arrays.asList(0, 1, 8, 9), harness.sessionClient.switched);
    }

    private static TermuxSharedProperties propertiesFrom(Context context, File file) {
        return new TermuxSharedProperties(context, "test",
            Collections.singletonList(file.getAbsolutePath()),
            TermuxPropertyConstants.TERMUX_APP_PROPERTIES_LIST,
            new TermuxSharedProperties.SharedPropertiesParserClient()) { };
    }

    @Test
    public void setSessionShortcutsLeavesUnconfiguredBindingsUnbound() throws Exception {
        File file = File.createTempFile("termux-properties-test", ".properties");
        file.deleteOnExit();
        Harness harness = createHarness(10);

        harness.client.setSessionShortcuts(propertiesFrom(harness.activity, file));
        Assert.assertFalse(harness.client.onKeyDown(KeyEvent.KEYCODE_9,
            keyDown(KeyEvent.KEYCODE_9, CTRL_SHIFT), null));
        Assert.assertFalse(harness.client.onKeyDown(KeyEvent.KEYCODE_0,
            keyDown(KeyEvent.KEYCODE_0, CTRL_SHIFT), null));
        Assert.assertFalse(harness.client.onKeyDown(KeyEvent.KEYCODE_1,
            keyDown(KeyEvent.KEYCODE_1, CTRL_SHIFT), null));
        Assert.assertFalse(harness.client.onKeyDown(KeyEvent.KEYCODE_S,
            keyDown(KeyEvent.KEYCODE_S, CTRL_SHIFT), null));
        Assert.assertTrue(harness.sessionClient.switched.isEmpty());
        Assert.assertTrue(harness.sessionClient.added.isEmpty());
    }

    @Test
    public void setSessionShortcutsLoadsConfiguredDigitsAndExplicitActionWins() throws Exception {
        File file = File.createTempFile("termux-properties-test", ".properties");
        file.deleteOnExit();
        Files.write(file.toPath(),
            ("shortcut.select-session-1=Ctrl+Shift+1\n"
                + "shortcut.select-session-9=Ctrl+Shift+9\n"
                + "shortcut.select-session-0=Ctrl+Shift+0\n"
                + "shortcut.create-session=Ctrl+Shift+1\n").getBytes(StandardCharsets.UTF_8));
        Harness harness = createHarness(10);

        harness.client.setSessionShortcuts(propertiesFrom(harness.activity, file));
        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_9,
            keyDown(KeyEvent.KEYCODE_9, CTRL_SHIFT), null));
        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_0,
            keyDown(KeyEvent.KEYCODE_0, CTRL_SHIFT), null));
        Assert.assertEquals(Arrays.asList(8, 9), harness.sessionClient.switched);
        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_1,
            keyDown(KeyEvent.KEYCODE_1, CTRL_SHIFT), null));
        Assert.assertEquals(1, harness.sessionClient.added.size());
        Assert.assertEquals(Arrays.asList(8, 9), harness.sessionClient.switched);
    }

    @Test
    public void setSessionShortcutsLoadsFontSizeShortcuts() throws Exception {
        File file = File.createTempFile("termux-properties-test", ".properties");
        file.deleteOnExit();
        Files.write(file.toPath(),
            ("shortcut.font-size-increase=Ctrl+Shift+Equal\n"
                + "shortcut.font-size-decrease=Ctrl+Shift+Minus\n"
                + "shortcut.font-size-reset=Ctrl+Shift+Backspace\n").getBytes(StandardCharsets.UTF_8));
        Harness harness = createHarness(0, Collections.emptyList());
        TermuxSharedProperties properties = propertiesFrom(harness.activity, file);

        Assert.assertEquals(Integer.valueOf('='),
            properties.getInternalPropertyValue(TermuxPropertyConstants.KEY_SHORTCUT_FONT_SIZE_INCREASE, true));
        Assert.assertEquals(Integer.valueOf('-'),
            properties.getInternalPropertyValue(TermuxPropertyConstants.KEY_SHORTCUT_FONT_SIZE_DECREASE, true));
        Assert.assertEquals(Integer.valueOf(TermuxPropertyConstants.SHORTCUT_KEY_BACKSPACE_CODEPOINT),
            properties.getInternalPropertyValue(TermuxPropertyConstants.KEY_SHORTCUT_FONT_SIZE_RESET, true));

        harness.client.setSessionShortcuts(properties);
        Field shortcutsField = TermuxTerminalViewClient.class.getDeclaredField("mSessionShortcuts");
        shortcutsField.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<KeyboardShortcut> shortcuts = (List<KeyboardShortcut>) shortcutsField.get(harness.client);
        Assert.assertEquals(3, shortcuts.size());
        Assert.assertEquals(TermuxPropertyConstants.ACTION_SHORTCUT_FONT_SIZE_INCREASE,
            KeyboardShortcut.find(shortcuts, '=', true, true, false).shortcutAction);
        Assert.assertEquals(TermuxPropertyConstants.ACTION_SHORTCUT_FONT_SIZE_DECREASE,
            KeyboardShortcut.find(shortcuts, '-', true, true, false).shortcutAction);
        Assert.assertEquals(TermuxPropertyConstants.ACTION_SHORTCUT_FONT_SIZE_RESET,
            KeyboardShortcut.find(shortcuts, TermuxPropertyConstants.SHORTCUT_KEY_BACKSPACE_CODEPOINT,
                true, true, false).shortcutAction);
        Assert.assertNull(KeyboardShortcut.find(shortcuts, '=', true, false, false));
    }

    @Test
    public void maxSessionsLimitAllowsSessionsNineAndTen() throws Exception {
        Field maxSessionsField = TermuxTerminalSessionActivityClient.class.getDeclaredField("MAX_SESSIONS");
        maxSessionsField.setAccessible(true);
        Assert.assertEquals(10, maxSessionsField.getInt(null));

        Harness harness = createHarness(0);
        List<TerminalSession> sessions = new ArrayList<>();
        for (int i = 0; i < 10; i++) sessions.add(unstartedSession(harness, "s" + i));
        attachService(harness, sessions);
        TermuxTerminalSessionActivityClient realClient =
            new TermuxTerminalSessionActivityClient(harness.activity);

        realClient.addNewSession(false, null);

        Assert.assertEquals(10, harness.activity.getTermuxService().getTermuxSessionsSize());
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(dialog);
        Assert.assertTrue(dialog.isShowing());
    }

    @Test
    public void configuredCtrlShiftShortcutStillRoutes() throws Exception {
        Harness harness = createHarness(3);
        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_N, keyDown(KeyEvent.KEYCODE_N, CTRL_SHIFT), null));
        Assert.assertEquals(Collections.singletonList(true), harness.sessionClient.switchedDirections);
    }

    @Test
    public void killShortcutShowsConfirmationAndCancelIsNoOp() throws Exception {
        Harness harness = createHarness(1);
        TerminalSession session = unstartedSession(harness, "work");
        attachCurrentSession(harness, session);

        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_Q, keyDown(KeyEvent.KEYCODE_Q, CTRL_SHIFT), null));

        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(dialog);
        Assert.assertTrue(dialog.isShowing());
        TextView messageView = dialog.findViewById(android.R.id.message);
        Assert.assertNotNull(messageView);
        Assert.assertTrue(messageView.getText().toString().contains("work"));
        Assert.assertTrue(harness.sessionClient.closed.isEmpty());

        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        Assert.assertTrue(harness.sessionClient.closed.isEmpty());
    }

    @Test
    public void killShortcutConfirmClosesCurrentSession() throws Exception {
        Harness harness = createHarness(1);
        TerminalSession session = unstartedSession(harness, "work");
        attachCurrentSession(harness, session);

        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_Q, keyDown(KeyEvent.KEYCODE_Q, CTRL_SHIFT), null));
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(dialog);

        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        Assert.assertEquals(Collections.singletonList(session), harness.sessionClient.closed);
    }

    @Test
    public void killShortcutCodePointFallbackShowsConfirmation() throws Exception {
        Harness harness = createHarness(1);
        TerminalSession session = unstartedSession(harness, "work");
        attachCurrentSession(harness, session);

        Assert.assertFalse(harness.client.onCodePoint('q', true, session));
        Assert.assertNull(ShadowAlertDialog.getLatestAlertDialog());
        Assert.assertTrue(harness.client.onCodePoint('Q', true, session));
        Assert.assertNotNull(ShadowAlertDialog.getLatestAlertDialog());
    }

    @Test
    public void closingLastSessionFinishesActivity() throws Exception {
        Harness harness = createHarness(0);
        TerminalSession session = attachLastSession(harness, false);
        TermuxTerminalSessionActivityClient realClient =
            new TermuxTerminalSessionActivityClient(harness.activity);

        realClient.closeSession(session);

        Assert.assertEquals(0, harness.activity.getTermuxService().getTermuxSessionsSize());
        Assert.assertTrue(harness.activity.isFinishing());
    }

    @Test
    public void hardwareEscapeClosesOpenDrawerAndConsumesKeyUp() throws Exception {
        Harness harness = createHarness(3);
        harness.drawer.openDrawer(Gravity.LEFT);

        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_ESCAPE, keyDown(KeyEvent.KEYCODE_ESCAPE, 0), null));
        Assert.assertFalse(harness.drawer.isDrawerOpen(Gravity.LEFT));
        Assert.assertTrue(harness.client.onKeyUp(KeyEvent.KEYCODE_ESCAPE, keyUp(KeyEvent.KEYCODE_ESCAPE, 0)));

        Assert.assertFalse(harness.client.onKeyDown(KeyEvent.KEYCODE_ESCAPE, keyDown(KeyEvent.KEYCODE_ESCAPE, 0), null));
        Assert.assertFalse(harness.client.onKeyUp(KeyEvent.KEYCODE_ESCAPE, keyUp(KeyEvent.KEYCODE_ESCAPE, 0)));
    }

    @Test
    public void imeEnterInOpenDrawerActivatesHighlightedSession() throws Exception {
        Harness harness = createHarness(3);
        harness.drawer.openDrawer(Gravity.LEFT);
        harness.listView.setItemChecked(1, true);

        Assert.assertTrue(harness.client.onCodePoint('m', true, null));
        Assert.assertEquals(Collections.singletonList(1), harness.sessionClient.switched);
        Assert.assertFalse(harness.drawer.isDrawerOpen(Gravity.LEFT));

        harness.drawer.openDrawer(Gravity.LEFT);
        harness.listView.setItemChecked(2, true);
        Assert.assertTrue(harness.client.onCodePoint(106, true, null));
        Assert.assertEquals(Arrays.asList(1, 2), harness.sessionClient.switched);
        Assert.assertFalse(harness.drawer.isDrawerOpen(Gravity.LEFT));

        Assert.assertFalse(harness.client.onCodePoint('m', true, null));
    }

    @Test
    public void hardwareAltCtrlShiftDigitsNineAndZeroPassThrough() throws Exception {
        Harness harness = createHarness(10);
        int metaState = CTRL_SHIFT | KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON;
        Assert.assertFalse(harness.client.onKeyDown(KeyEvent.KEYCODE_9, keyDown(KeyEvent.KEYCODE_9, metaState), null));
        Assert.assertFalse(harness.client.onKeyDown(KeyEvent.KEYCODE_0, keyDown(KeyEvent.KEYCODE_0, metaState), null));
        Assert.assertTrue(harness.sessionClient.switched.isEmpty());
    }

    @Test
    public void altCtrlShiftDigitCodePointDoesNotSwitchSession() throws Exception {
        Harness harness = createHarness(10);
        Assert.assertFalse(harness.client.onCodePoint('!', true, true, null));
        Assert.assertFalse(harness.client.onCodePoint(')', true, true, null));
        Assert.assertTrue(harness.sessionClient.switched.isEmpty());

        Assert.assertTrue(harness.client.onCodePoint('!', true, false, null));
        Assert.assertEquals(Collections.singletonList(0), harness.sessionClient.switched);
    }

    @Test
    public void outOfOrderKeyReleasesKeepConsumptionPerKey() throws Exception {
        Harness harness = createHarness(3);
        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_1, keyDown(KeyEvent.KEYCODE_1, CTRL_SHIFT), null));
        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_2, keyDown(KeyEvent.KEYCODE_2, CTRL_SHIFT), null));
        Assert.assertEquals(Arrays.asList(0, 1), harness.sessionClient.switched);

        Assert.assertTrue(harness.client.onKeyUp(KeyEvent.KEYCODE_1, keyUp(KeyEvent.KEYCODE_1, CTRL_SHIFT)));
        Assert.assertTrue(harness.client.onKeyUp(KeyEvent.KEYCODE_2, keyUp(KeyEvent.KEYCODE_2, CTRL_SHIFT)));
        Assert.assertFalse(harness.client.onKeyUp(KeyEvent.KEYCODE_1, keyUp(KeyEvent.KEYCODE_1, CTRL_SHIFT)));
        Assert.assertFalse(harness.client.onKeyUp(KeyEvent.KEYCODE_2, keyUp(KeyEvent.KEYCODE_2, CTRL_SHIFT)));
    }

    @Test
    public void freshUnconsumedDownClearsStaleReleaseSwallow() throws Exception {
        Harness harness = createHarness(3);
        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_1, keyDown(KeyEvent.KEYCODE_1, CTRL_SHIFT), null));
        Assert.assertFalse(harness.client.onKeyDown(KeyEvent.KEYCODE_1, keyDown(KeyEvent.KEYCODE_1, 0), null));
        Assert.assertFalse(harness.client.onKeyUp(KeyEvent.KEYCODE_1, keyUp(KeyEvent.KEYCODE_1, 0)));
    }

    @Test
    public void windowFocusLossClearsConsumedKeys() throws Exception {
        Harness harness = createHarness(3);
        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_1, keyDown(KeyEvent.KEYCODE_1, CTRL_SHIFT), null));
        Assert.assertEquals(Collections.singletonList(0), harness.sessionClient.switched);

        harness.client.onWindowFocusChanged(false);
        Assert.assertFalse(harness.client.onKeyUp(KeyEvent.KEYCODE_1, keyUp(KeyEvent.KEYCODE_1, CTRL_SHIFT)));
    }

    @Test
    public void modalFocusLossClearsStaleConsumedKey() throws Exception {
        Harness harness = createHarness(1);
        TerminalSession session = unstartedSession(harness, "work");
        attachCurrentSession(harness, session);

        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_Q,
            keyDown(KeyEvent.KEYCODE_Q, CTRL_SHIFT), session));
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(dialog);

        harness.activity.onWindowFocusChanged(false);
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        Assert.assertFalse(harness.client.onKeyUp(KeyEvent.KEYCODE_Q, keyUp(KeyEvent.KEYCODE_Q, CTRL_SHIFT)));
    }

    @Test
    public void openingDrawerHighlightsCurrentSession() throws Exception {
        Harness harness = createHarness(3);
        List<TerminalSession> sessions = new ArrayList<>();
        for (int i = 0; i < 3; i++) sessions.add(unstartedSession(harness, "s" + i));
        attachService(harness, sessions);
        attachCurrentSession(harness, sessions.get(1));

        harness.drawer.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY));
        harness.drawer.layout(0, 0, 300, 300);
        harness.drawer.openDrawer(Gravity.LEFT, false);
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        Assert.assertEquals(1, harness.listView.getCheckedItemPosition());
    }

    @Test
    public void pageKeysUseFallbackPageSizeWhenListNotLaidOut() throws Exception {
        Harness harness = createHarness(10);
        harness.drawer.openDrawer(Gravity.LEFT);
        harness.listView.setItemChecked(0, true);

        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_PAGE_DOWN,
            keyDown(KeyEvent.KEYCODE_PAGE_DOWN, 0), null));
        int afterPageDown = harness.listView.getCheckedItemPosition();
        Assert.assertTrue(afterPageDown > 1);
        Assert.assertTrue(afterPageDown <= 9);

        Assert.assertTrue(harness.client.onKeyDown(KeyEvent.KEYCODE_PAGE_UP,
            keyDown(KeyEvent.KEYCODE_PAGE_UP, 0), null));
        Assert.assertTrue(harness.listView.getCheckedItemPosition() < afterPageDown);
    }

    @Test
    public void closingRunningNonLastSessionKillsAndRemovesIt() throws Exception {
        RecordingOsKillShadow.reset();
        Harness harness = createHarness(2);
        TerminalSession target = unstartedSession(harness, "target");
        setRunning(target, 999999);
        TerminalSession other = unstartedSession(harness, "other");

        TermuxService service = attachService(harness, Arrays.asList(target, other));
        ExecutionCommand targetCommand = service.getTermuxSession(0).getExecutionCommand();
        attachCurrentSession(harness, target);
        TermuxTerminalSessionActivityClient realClient =
            new TermuxTerminalSessionActivityClient(harness.activity);

        realClient.closeSession(target);

        Assert.assertEquals(999999, RecordingOsKillShadow.lastKilledPid);
        Assert.assertEquals(OsConstants.SIGKILL, RecordingOsKillShadow.lastKilledSignal);
        Assert.assertTrue(targetCommand.isStateFailed());
        Assert.assertEquals(1, service.getTermuxSessionsSize());
        Assert.assertSame(other, service.getTermuxSession(0).getTerminalSession());
        Assert.assertSame(other, harness.activity.getCurrentSession());
        Assert.assertFalse(harness.activity.isFinishing());
    }

    @Test
    public void closingRunningSessionWithExecutedCommandStillKillsAndRemovesIt() throws Exception {
        RecordingOsKillShadow.reset();
        Harness harness = createHarness(2);
        TerminalSession target = unstartedSession(harness, "target");
        setRunning(target, 999999);
        setProgress(target, TerminalProgress.of(TerminalProgress.State.NORMAL, 42));
        TerminalSession other = unstartedSession(harness, "other");

        TermuxService service = attachService(harness, Arrays.asList(target, other));
        ExecutionCommand targetCommand = service.getTermuxSession(0).getExecutionCommand();
        targetCommand.setState(ExecutionCommand.ExecutionState.EXECUTED);
        attachCurrentSession(harness, target);
        TermuxTerminalSessionActivityClient realClient =
            new TermuxTerminalSessionActivityClient(harness.activity);

        realClient.closeSession(target);

        Assert.assertEquals(999999, RecordingOsKillShadow.lastKilledPid);
        Assert.assertEquals(OsConstants.SIGKILL, RecordingOsKillShadow.lastKilledSignal);
        Assert.assertTrue(targetCommand.hasExecuted());
        Assert.assertFalse(targetCommand.isStateFailed());
        Assert.assertSame(TerminalProgress.NONE, target.getProgress());
        Assert.assertEquals(Collections.singletonList(TerminalProgress.NONE), harness.sessionClient.progress);
        Assert.assertEquals(1, service.getTermuxSessionsSize());
        Assert.assertSame(other, service.getTermuxSession(0).getTerminalSession());
    }

    @Test
    public void closingRunningLastSessionKillsAndFinishesActivity() throws Exception {
        Harness harness = createHarness(0);
        TerminalSession session = attachLastSession(harness, true);
        TermuxTerminalSessionActivityClient realClient =
            new TermuxTerminalSessionActivityClient(harness.activity);

        realClient.closeSession(session);

        Assert.assertEquals(0, harness.activity.getTermuxService().getTermuxSessionsSize());
        Assert.assertTrue(harness.activity.isFinishing());
    }

    private static TerminalSession attachLastSession(Harness harness, boolean running) throws Exception {
        TermuxService service = Robolectric.buildService(TermuxService.class).get();
        TermuxShellManager shellManager = new TermuxShellManager(harness.activity);
        Field shellManagerField = TermuxService.class.getDeclaredField("mShellManager");
        shellManagerField.setAccessible(true);
        shellManagerField.set(service, shellManager);
        Field serviceField = TermuxActivity.class.getDeclaredField("mTermuxService");
        serviceField.setAccessible(true);
        serviceField.set(harness.activity, service);

        TerminalSession session = unstartedSession(harness, "solo");
        Field pidField = TerminalSession.class.getDeclaredField("mShellPid");
        pidField.setAccessible(true);
        pidField.set(session, running ? 999999 : -1);
        if (running) {
            Field reapedField = TerminalSession.class.getDeclaredField("mReaped");
            reapedField.setAccessible(true);
            reapedField.set(session, true);
        }

        ExecutionCommand command = new ExecutionCommand(1, "/system/bin/sh", new String[0], null, "/",
            "terminal-session", false);
        if (running) command.setState(ExecutionCommand.ExecutionState.EXECUTING);
        Constructor<TermuxSession> constructor = TermuxSession.class.getDeclaredConstructor(
            TerminalSession.class, ExecutionCommand.class, TermuxSession.TermuxSessionClient.class, boolean.class);
        constructor.setAccessible(true);
        TermuxSession termuxSession = constructor.newInstance(session, command, service, false);
        shellManager.mTermuxSessions.add(termuxSession);
        return session;
    }

}
