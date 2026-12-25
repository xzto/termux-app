package com.termux.terminal;

import com.termux.app.TerminalTestProperties;
import com.termux.app.TermuxActivity;
import com.termux.app.TermuxService;
import com.termux.app.terminal.TermuxTerminalSessionActivityClient;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import com.termux.shared.termux.shell.TermuxShellManager;
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.termux.shared.termux.terminal.TermuxTerminalSessionClientBase;
import com.termux.shared.shell.command.ExecutionCommand;
import com.termux.view.TerminalView;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class SessionFocusColorLifecycleTest {

    private static final byte[] FOCUS_IN = "\033[I".getBytes(StandardCharsets.UTF_8);
    private static final byte[] FOCUS_OUT = "\033[O".getBytes(StandardCharsets.UTF_8);
    private static final byte[] LIGHT_REPORT = "\033[?997;2n".getBytes(StandardCharsets.UTF_8);

    private static final class RecordingClient extends TermuxTerminalSessionClientBase {
    }

    private static final class RecordingBackend implements SessionBackend {
        final List<Boolean> focusRequests = new ArrayList<>();
        final List<Boolean> colorSchemeUpdates = new ArrayList<>();
        int setColorsCalls;
        int[] lastColors;
        boolean focusEnabled;
        boolean colorSchemeEnabled;
        boolean colorSchemeValid;
        boolean dark;
        int closes;

        @Override public void feed(byte[] bytes, int length) { }
        @Override public void resize(int columns, int rows, int cellWidth, int cellHeight) { }

        @Override public void reset() {
            focusEnabled = false;
            colorSchemeEnabled = false;
        }

        @Override public void updateTerminalSessionClient(TerminalSessionClient client) { }

        @Override public void setColorScheme(boolean dark) {
            colorSchemeValid = true;
            this.dark = dark;
            colorSchemeUpdates.add(dark);
        }

        @Override public void setColors(int[] colors) {
            setColorsCalls++;
            lastColors = colors.clone();
        }

        @Override public byte[] encodeColorScheme() {
            if (!colorSchemeEnabled || !colorSchemeValid) return null;
            return dark ? "\033[?997;1n".getBytes(StandardCharsets.UTF_8) : LIGHT_REPORT.clone();
        }

        @Override public byte[] encodeFocus(boolean gained) {
            focusRequests.add(gained);
            if (!focusEnabled) return null;
            return gained ? FOCUS_IN.clone() : FOCUS_OUT.clone();
        }

        @Override public String getTitle() { return null; }
        @Override public TerminalViewport getViewport() { return null; }
        @Override public SessionFrame getFrame() { return null; }
        @Override public byte[] drainReplies() { return new byte[0]; }
        @Override public void complete(int exitStatus) { }
        @Override public void close() { closes++; }
    }

    private static final class OpenSession {
        final TerminalSession session;
        final RecordingBackend backend;
        final List<byte[]> writes = new ArrayList<>();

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
            session.mOutboundSink = (data, offset, count) -> {
                byte[] copy = new byte[count];
                System.arraycopy(data, offset, copy, 0, count);
                writes.add(copy);
                return ByteQueue.OfferResult.ACCEPTED;
            };
            session.mShellPid = 1234;
            backend.closes = 0;
        }

        byte[] outbound() {
            int total = 0;
            for (byte[] write : writes) total += write.length;
            byte[] result = new byte[total];
            int offset = 0;
            for (byte[] write : writes) {
                System.arraycopy(write, 0, result, offset, write.length);
                offset += write.length;
            }
            return result;
        }
    }

    private static void setField(Class<?> clazz, Object target, String name, Object value) throws Exception {
        Field field = clazz.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static TermuxActivity buildActivity(TerminalSession session) throws Exception {
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        setField(TermuxActivity.class, activity, "mIsVisible", true);
        setField(TermuxActivity.class, activity, "mPreferences", TermuxAppSharedPreferences.build(activity, true));
        setField(TermuxActivity.class, activity, "mProperties", TermuxAppSharedProperties.init(activity));
        TerminalView view = new TerminalView(activity, null);
        if (session != null) setField(TerminalView.class, view, "mTermSession", session);
        setField(TermuxActivity.class, activity, "mTerminalView", view);
        return activity;
    }

    private static TermuxService attachService(TermuxActivity activity, TerminalSession... sessions) throws Exception {
        TermuxService service = Robolectric.buildService(TermuxService.class).get();
        TermuxShellManager shellManager = new TermuxShellManager(activity);
        setField(TermuxService.class, service, "mShellManager", shellManager);
        setField(TermuxActivity.class, activity, "mTermuxService", service);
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

    @Test
    public void windowFocusLifecycleOnlyTracksCurrentSessionAndClearsOnBackground() throws Exception {
        OpenSession open = new OpenSession();
        open.backend.focusEnabled = true;
        TermuxActivity activity = buildActivity(open.session);
        TermuxTerminalSessionActivityClient client = new TermuxTerminalSessionActivityClient(activity);
        setField(TermuxActivity.class, activity, "mTermuxTerminalSessionActivityClient", client);

        Assert.assertFalse(client.isSessionFocused(open.session));
        activity.onWindowFocusChanged(true);
        Assert.assertTrue(client.isSessionFocused(open.session));
        Assert.assertEquals("\033[I", new String(open.outbound(), StandardCharsets.UTF_8));

        activity.onWindowFocusChanged(true);
        Assert.assertEquals("\033[I", new String(open.outbound(), StandardCharsets.UTF_8));

        activity.onWindowFocusChanged(false);
        Assert.assertFalse(client.isSessionFocused(open.session));
        Assert.assertEquals("\033[I\033[O", new String(open.outbound(), StandardCharsets.UTF_8));

        activity.onWindowFocusChanged(true);
        Assert.assertEquals("\033[I\033[O\033[I", new String(open.outbound(), StandardCharsets.UTF_8));

        setField(TermuxActivity.class, activity, "mIsVisible", false);
        client.onStop();
        Assert.assertFalse(client.isSessionFocused(open.session));
        Assert.assertEquals("\033[I\033[O\033[I\033[O",
            new String(open.outbound(), StandardCharsets.UTF_8));

        client.onWindowFocusChanged(true);
        Assert.assertEquals("\033[I\033[O\033[I\033[O",
            new String(open.outbound(), StandardCharsets.UTF_8));

        setField(TermuxActivity.class, activity, "mIsVisible", true);
        client.onWindowFocusChanged(true);
        Assert.assertEquals("\033[I\033[O\033[I\033[O\033[I",
            new String(open.outbound(), StandardCharsets.UTF_8));
    }

    @Test
    public void resetWhileActivityFocusedPreservesHostFocusForLaterFocusLoss() throws Exception {
        OpenSession open = new OpenSession();
        open.backend.focusEnabled = true;
        TermuxActivity activity = buildActivity(open.session);
        TermuxTerminalSessionActivityClient client = new TermuxTerminalSessionActivityClient(activity);
        setField(TermuxActivity.class, activity, "mTermuxTerminalSessionActivityClient", client);

        activity.onWindowFocusChanged(true);
        Assert.assertEquals("\033[I", new String(open.outbound(), StandardCharsets.UTF_8));

        open.session.reset();
        Assert.assertEquals("\033[I", new String(open.outbound(), StandardCharsets.UTF_8));

        open.backend.focusEnabled = true;
        activity.onWindowFocusChanged(false);
        Assert.assertEquals("\033[I\033[O", new String(open.outbound(), StandardCharsets.UTF_8));
    }

    @Test
    public void switchingCurrentSessionMovesFocusAndClearingServiceClientLosesFocus() throws Exception {
        OpenSession first = new OpenSession();
        OpenSession second = new OpenSession();
        first.backend.focusEnabled = true;
        second.backend.focusEnabled = true;
        TermuxActivity activity = buildActivity(first.session);
        TermuxService service = attachService(activity, first.session, second.session);
        TermuxTerminalSessionActivityClient client = new TermuxTerminalSessionActivityClient(activity);
        setField(TermuxActivity.class, activity, "mTermuxTerminalSessionActivityClient", client);

        client.onWindowFocusChanged(true);
        Assert.assertEquals("\033[I", new String(first.outbound(), StandardCharsets.UTF_8));

        client.setCurrentSession(second.session);
        Assert.assertEquals("\033[I\033[O", new String(first.outbound(), StandardCharsets.UTF_8));
        Assert.assertEquals("\033[I", new String(second.outbound(), StandardCharsets.UTF_8));
        Assert.assertFalse(client.isSessionFocused(first.session));
        Assert.assertTrue(client.isSessionFocused(second.session));

        service.unsetTermuxTerminalSessionClient();
        Assert.assertEquals("\033[I\033[O", new String(second.outbound(), StandardCharsets.UTF_8));
    }

    @Test
    public void serviceRefreshPushesPaletteAndReportsDarkLightChanges() throws Exception {
        int[] originalDefaults = TerminalColors.COLOR_SCHEME.mDefaultColors.clone();
        File fallback = File.createTempFile("termux-focus-colors", ".properties");
        Assert.assertTrue(fallback.delete());
        File termuxProperties = File.createTempFile("termux-focus-props", ".properties");
        Files.write(termuxProperties.toPath(), "night-mode-terminal=dark\n".getBytes(StandardCharsets.US_ASCII));
        TermuxAppSharedProperties properties = TerminalTestProperties.install(
            org.robolectric.RuntimeEnvironment.getApplication(), termuxProperties);
        try {
            OpenSession open = new OpenSession();
            TermuxActivity activity = buildActivity(open.session);
            TermuxService service = attachService(activity, open.session);
            setField(TermuxService.class, service, "mFallbackColorsFile", fallback);
            setField(TermuxService.class, service, "mProperties", properties);

            service.refreshTerminalColorScheme();
            Assert.assertEquals(Arrays.asList(true), open.backend.colorSchemeUpdates);
            Assert.assertTrue(Arrays.equals(TerminalColors.COLOR_SCHEME.mDefaultColors, open.backend.lastColors));
            Assert.assertTrue(open.writes.isEmpty());

            Files.write(fallback.toPath(), "color1=#123456\n".getBytes(StandardCharsets.US_ASCII));
            open.backend.colorSchemeEnabled = true;
            TerminalTestProperties.setProperty(properties, "night-mode-terminal", "light");
            service.refreshTerminalColorScheme();
            Assert.assertEquals(Arrays.asList(true, false), open.backend.colorSchemeUpdates);
            Assert.assertEquals(0xff123456, open.backend.lastColors[1]);
            Assert.assertEquals("\033[?997;2n", new String(open.outbound(), StandardCharsets.UTF_8));

            service.refreshTerminalColorScheme();
            Assert.assertEquals(Arrays.asList(true, false), open.backend.colorSchemeUpdates);
            Assert.assertEquals("\033[?997;2n", new String(open.outbound(), StandardCharsets.UTF_8));
        } finally {
            TerminalTestProperties.restore();
            fallback.delete();
            termuxProperties.delete();
            System.arraycopy(originalDefaults, 0, TerminalColors.COLOR_SCHEME.mDefaultColors, 0,
                originalDefaults.length);
        }
    }
}
