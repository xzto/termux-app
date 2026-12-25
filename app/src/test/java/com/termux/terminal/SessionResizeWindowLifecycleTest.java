package com.termux.terminal;

import com.termux.app.TerminalTestProperties;
import com.termux.app.TermuxActivity;
import com.termux.app.TermuxService;
import com.termux.app.terminal.TerminalResizeWindow;
import com.termux.shared.shell.command.ExecutionCommand;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.shared.termux.shell.TermuxShellManager;
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.termux.shared.termux.terminal.TermuxTerminalSessionClientBase;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class SessionResizeWindowLifecycleTest {

    private static final String KEY = TermuxPropertyConstants.KEY_TERMINAL_RESIZE_WINDOW;

    private static final class RecordingBackend implements SessionBackend {
        final List<int[]> resizes = new ArrayList<>();
        final List<TerminalSemanticPrompt> pendingPrompts = new ArrayList<>();
        List<TerminalProgramStatus> programStatus = Collections.emptyList();
        boolean resizeWindowEnabled;
        int[] pendingResize;
        int closes;
        final List<Integer> cursorStyles = new ArrayList<>();
        final List<Boolean> cursorBlinks = new ArrayList<>();

        void enqueue(int rows, int columns) {
            pendingResize = new int[]{rows, columns};
        }

        @Override public void feed(byte[] bytes, int length) { }
        @Override public void resize(int columns, int rows, int cellWidth, int cellHeight) {
            resizes.add(new int[]{columns, rows, cellWidth, cellHeight});
        }
        @Override public void reset() { }
        @Override public void updateTerminalSessionClient(TerminalSessionClient client) { }
        @Override public void setResizeWindowEnabled(boolean enabled) {
            resizeWindowEnabled = enabled;
            if (!enabled) pendingResize = null;
        }
        @Override public void setCursorDefaults(int style, boolean blink) {
            cursorStyles.add(style);
            cursorBlinks.add(blink);
        }
        @Override public int[] takeResizeRequest() {
            if (pendingResize == null) return null;
            int[] request = pendingResize;
            pendingResize = null;
            return request;
        }
        @Override public List<TerminalSemanticPrompt> takeSemanticPrompts() {
            if (pendingPrompts.isEmpty()) return Collections.emptyList();
            List<TerminalSemanticPrompt> copy = new ArrayList<>(pendingPrompts);
            pendingPrompts.clear();
            return copy;
        }
        @Override public List<TerminalProgramStatus> getProgramStatusRecords() {
            return programStatus;
        }
        @Override public String getTitle() { return null; }
        @Override public TerminalEmulator getEmulator() { return null; }
        @Override public TerminalViewport getViewport() { return null; }
        @Override public SessionFrame getFrame() { return null; }
        @Override public byte[] drainReplies() { return new byte[0]; }
        @Override public void complete(int exitStatus) { }
        @Override public void close() {
            closes++;
            pendingResize = null;
        }
    }

    private static final class RecordingClient extends TermuxTerminalSessionClientBase {
    }

    private static final class OpenSession {
        final TerminalSession session;
        final RecordingBackend backend;

        OpenSession() {
            backend = new RecordingBackend();
            session = new TerminalSession("/system/bin/sh", "/",
                new String[]{"/system/bin/sh"}, new String[0], 10, new RecordingClient(),
                (output, columns, rows, cellWidth, cellHeight, transcriptRows, client) -> backend);
            boolean spawnFailed = false;
            try {
                session.updateSize(80, 24, 8, 16);
            } catch (RuntimeException | Error expected) {
                spawnFailed = true;
            }
            Assert.assertTrue("Native spawn must fail in JVM unit tests", spawnFailed);
            session.mBackendClosed = false;
            session.mOutboundSink = (data, offset, count) -> ByteQueue.OfferResult.ACCEPTED;
            session.mShellPid = 1234;
            backend.closes = 0;
        }
    }

    private TermuxAppSharedProperties mProperties;
    private TermuxShellManager shellManager;
    private ExecutionCommand shellCommand;

    @Before
    public void installProperties() throws Exception {
        mProperties = TerminalTestProperties.install(RuntimeEnvironment.getApplication());
    }

    @After
    public void clearSessions() throws Exception {
        if (shellManager != null) shellManager.mTermuxSessions.clear();
        TerminalTestProperties.restore();
    }

    private static void setField(Class<?> clazz, Object target, String name, Object value) throws Exception {
        Field field = clazz.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private TermuxService attachService(TermuxActivity activity, TerminalSession session) throws Exception {
        shellManager = TermuxShellManager.init(activity);
        shellManager.mTermuxSessions.clear();
        TermuxService service = Robolectric.buildService(TermuxService.class).get();
        setField(TermuxService.class, service, "mShellManager", shellManager);
        shellCommand = new ExecutionCommand(1, "/system/bin/sh", new String[0], null, "/",
            "terminal-session", false);
        Constructor<TermuxSession> constructor = TermuxSession.class.getDeclaredConstructor(
            TerminalSession.class, ExecutionCommand.class, TermuxSession.TermuxSessionClient.class, boolean.class);
        constructor.setAccessible(true);
        shellManager.mTermuxSessions.add(constructor.newInstance(session, shellCommand, service, false));
        return service;
    }

    @Test
    public void preferenceRoutesToLiveSessionAndRequestUsesBoundedResizePath() throws Exception {
        OpenSession open = new OpenSession();
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        TermuxService service = attachService(activity, open.session);
        Assert.assertFalse(mProperties.isTerminalResizeWindowEnabled());
        Assert.assertFalse(open.backend.resizeWindowEnabled);

        TerminalTestProperties.setProperty(mProperties, KEY, "true");
        service.refreshTerminalResizeWindowPolicy();
        Assert.assertTrue(open.backend.resizeWindowEnabled);

        open.backend.enqueue(30, 100);
        open.session.setResizeWindowEnabled(true);
        Assert.assertEquals(1, open.backend.resizes.size());
        Assert.assertTrue(Arrays.equals(new int[]{100, 30, 8, 16}, open.backend.resizes.get(0)));

        TerminalTestProperties.setProperty(mProperties, KEY, "false");
        TerminalResizeWindow.onPreferenceChanged(activity);
        Assert.assertFalse(open.backend.resizeWindowEnabled);
        open.backend.enqueue(40, 120);
        open.session.setResizeWindowEnabled(false);
        Assert.assertEquals(1, open.backend.resizes.size());
        Assert.assertNull(open.backend.pendingResize);
    }

    @Test
    public void preferenceCallbackAppliesToSessionsFromGlobalShellManager() throws Exception {
        OpenSession open = new OpenSession();
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        attachService(activity, open.session);
        TerminalTestProperties.setProperty(mProperties, KEY, "true");

        TerminalResizeWindow.onPreferenceChanged(activity);
        Assert.assertTrue(open.backend.resizeWindowEnabled);

        open.backend.enqueue(0, 132);
        open.session.setResizeWindowEnabled(true);
        Assert.assertEquals(1, open.backend.resizes.size());
        Assert.assertTrue(Arrays.equals(new int[]{132, 24, 8, 16}, open.backend.resizes.get(0)));

        TerminalTestProperties.setProperty(mProperties, KEY, "false");
        TerminalResizeWindow.onPreferenceChanged(activity);
        Assert.assertFalse(open.backend.resizeWindowEnabled);
    }

    @Test
    public void cursorPreferencesRouteToNativeDefaults() throws Exception {
        OpenSession open = new OpenSession();
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        TermuxService service = attachService(activity, open.session);

        TerminalTestProperties.setProperty(mProperties,
            TermuxPropertyConstants.KEY_TERMINAL_CURSOR_STYLE, "bar");
        TerminalTestProperties.setProperty(mProperties,
            TermuxPropertyConstants.KEY_TERMINAL_CURSOR_BLINK_RATE, "500");
        service.refreshTerminalCursorDefaults();
        int last = open.backend.cursorStyles.size() - 1;
        Assert.assertEquals(TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR,
            (int) open.backend.cursorStyles.get(last));
        Assert.assertTrue(open.backend.cursorBlinks.get(last));

        TerminalTestProperties.setProperty(mProperties,
            TermuxPropertyConstants.KEY_TERMINAL_CURSOR_STYLE, "underline");
        TerminalTestProperties.setProperty(mProperties,
            TermuxPropertyConstants.KEY_TERMINAL_CURSOR_BLINK_RATE, "0");
        service.refreshTerminalCursorDefaults();
        last = open.backend.cursorStyles.size() - 1;
        Assert.assertEquals(TerminalEmulator.TERMINAL_CURSOR_STYLE_UNDERLINE,
            (int) open.backend.cursorStyles.get(last));
        Assert.assertFalse(open.backend.cursorBlinks.get(last));
    }

    @Test
    public void killAllExecutionCommandsClearsSessionStateOnRemoval() throws Exception {
        OpenSession open = new OpenSession();
        open.backend.pendingPrompts.add(new TerminalSemanticPrompt(
            TerminalSemanticPrompt.Kind.PROMPT_START, TerminalSemanticPrompt.PromptKind.PRIMARY,
            false, 0, "", ""));
        open.backend.programStatus = Collections.singletonList(new TerminalProgramStatus(
            "id", TerminalProgramStatus.State.WORKING, TerminalProgramStatus.Kind.NONE, 25,
            "app", "title", "message"));
        open.session.setResizeWindowEnabled(true);
        Assert.assertEquals(TerminalSemanticPrompt.State.PROMPT, open.session.getSemanticPromptState());
        Assert.assertNotNull(open.session.getLastSemanticPrompt());
        Assert.assertFalse(open.session.getProgramStatusRecords().isEmpty());
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        TermuxService service = attachService(activity, open.session);
        Assert.assertNotNull(shellCommand);
        // Keep killIfExecuting from signaling mShellPid, which is a fake JVM PID.
        shellCommand.setState(ExecutionCommand.ExecutionState.SUCCESS);
        open.backend.enqueue(30, 100);

        java.lang.reflect.Method killAll = TermuxService.class.getDeclaredMethod(
            "killAllTermuxExecutionCommands");
        killAll.setAccessible(true);
        killAll.invoke(service);

        Assert.assertTrue(shellManager.mTermuxSessions.isEmpty());
        Assert.assertNull(open.backend.pendingResize);
        Assert.assertTrue(open.backend.resizes.isEmpty());
        Assert.assertEquals(TerminalSemanticPrompt.State.NONE, open.session.getSemanticPromptState());
        Assert.assertNull(open.session.getLastSemanticPrompt());
        Assert.assertTrue(open.session.getProgramStatusRecords().isEmpty());
    }

}
