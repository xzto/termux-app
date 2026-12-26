package com.termux.app.terminal;

import android.content.pm.PackageManager;

import com.termux.app.TerminalTestProperties;
import com.termux.app.TermuxActivity;
import com.termux.app.TermuxService;
import com.termux.shared.shell.command.ExecutionCommand;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.shared.termux.shell.TermuxShellManager;
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.termux.terminal.GhosttyBackendFactory;
import com.termux.terminal.TerminalSession;
import com.termux.view.TerminalView;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.shadows.ShadowToast;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

@RunWith(RobolectricTestRunner.class)
public class TermuxTerminalSessionActivityClientExitTest {

    private TermuxAppSharedProperties mProperties;

    @Before
    public void setUp() throws Exception {
        mProperties = TerminalTestProperties.install(RuntimeEnvironment.getApplication());
    }

    @After
    public void tearDown() throws Exception {
        TerminalTestProperties.restore();
    }

    private static final class RecordingSessionClient extends TermuxTerminalSessionActivityClient {
        final List<TerminalSession> closed = new ArrayList<>();

        RecordingSessionClient(TermuxActivity activity) {
            super(activity);
        }

        @Override
        public void closeSession(TerminalSession session) {
            closed.add(session);
        }
    }

    private static final class Harness {
        final TermuxActivity activity;
        final TermuxService service;
        final TermuxShellManager shellManager;
        final TermuxTerminalSessionActivityClient client;
        final AtomicLong clock = new AtomicLong(1000);

        Harness() throws Exception {
            activity = Robolectric.buildActivity(TermuxActivity.class).get();
            setField(TermuxActivity.class, activity, "mIsVisible", true);
            setField(TermuxActivity.class, activity, "mProperties", TermuxAppSharedProperties.init(activity));
            service = Robolectric.buildService(TermuxService.class).get();
            shellManager = new TermuxShellManager(activity);
            setField(TermuxService.class, service, "mShellManager", shellManager);
            setField(TermuxActivity.class, activity, "mTermuxService", service);
            client = new TermuxTerminalSessionActivityClient(activity);
        }

        TerminalSession newSession(TermuxTerminalSessionActivityClient client) {
            return new TerminalSession("/system/bin/sh", "/",
                new String[]{"/system/bin/sh"}, new String[0], 10, client,
                GhosttyBackendFactory.getFactory(), clock::get);
        }

        void addSession(TerminalSession session, boolean pluginPending) throws Exception {
            ExecutionCommand command = new ExecutionCommand(1, "/system/bin/sh", new String[0], null, "/",
                "terminal-session", false);
            if (pluginPending) {
                command.isPluginExecutionCommand = true;
                command.resultConfig.resultDirectoryPath = "/tmp/termux-exit-test";
            }
            Constructor<TermuxSession> constructor = TermuxSession.class.getDeclaredConstructor(
                TerminalSession.class, ExecutionCommand.class, TermuxSession.TermuxSessionClient.class, boolean.class);
            constructor.setAccessible(true);
            shellManager.mTermuxSessions.add(constructor.newInstance(session, command, service, false));
        }
    }

    private static void setField(Class<?> clazz, Object target, String name, Object value) throws Exception {
        Field field = clazz.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static void markFinished(TerminalSession session, int exitStatus) throws Exception {
        Field pid = TerminalSession.class.getDeclaredField("mShellPid");
        pid.setAccessible(true);
        pid.setInt(session, -1);
        Field status = TerminalSession.class.getDeclaredField("mShellExitStatus");
        status.setAccessible(true);
        status.setInt(session, exitStatus);
    }

    private static void attachCurrentSession(TermuxActivity activity, TerminalSession session) throws Exception {
        TerminalView terminalView = new TerminalView(activity, null);
        setField(TerminalView.class, terminalView, "mTermSession", session);
        setField(TermuxActivity.class, activity, "mTerminalView", terminalView);
    }

    @Test
    public void normalExitWithNonZeroCodeAutoClosesLastSession() throws Exception {
        Harness harness = new Harness();
        TerminalSession session = harness.newSession(harness.client);
        harness.addSession(session, false);
        attachCurrentSession(harness.activity, session);
        markFinished(session, 1);
        harness.clock.addAndGet(600);

        harness.client.onSessionFinished(session);

        Assert.assertFalse(session.isRunning());
        Assert.assertEquals(0, harness.service.getTermuxSessionsSize());
        Assert.assertTrue(harness.activity.isFinishing());
    }

    @Test
    public void earlyExitWithNonZeroCodeRetainsFinishedSession() throws Exception {
        Harness harness = new Harness();
        TerminalSession session = harness.newSession(harness.client);
        harness.addSession(session, false);
        attachCurrentSession(harness.activity, session);
        markFinished(session, 1);
        harness.clock.addAndGet(100);

        harness.client.onSessionFinished(session);

        // Retaining the finished session keeps its buffer and press-Enter message visible.
        Assert.assertEquals(1, harness.service.getTermuxSessionsSize());
        Assert.assertSame(session, harness.service.getTermuxSession(0).getTerminalSession());
        Assert.assertSame(session, harness.activity.getCurrentSession());
        Assert.assertFalse(harness.activity.isFinishing());
    }

    @Test
    public void earlyExitAtThresholdBoundaryAutoCloses() throws Exception {
        Harness retainedHarness = new Harness();
        TerminalSession retained = retainedHarness.newSession(retainedHarness.client);
        retainedHarness.addSession(retained, false);
        markFinished(retained, 1);
        retainedHarness.clock.addAndGet(TermuxPropertyConstants.DEFAULT_IVALUE_TERMINAL_EXIT_RETAIN_MS - 1);
        retainedHarness.client.onSessionFinished(retained);
        Assert.assertEquals(1, retainedHarness.service.getTermuxSessionsSize());

        Harness removedHarness = new Harness();
        TerminalSession removed = removedHarness.newSession(removedHarness.client);
        removedHarness.addSession(removed, false);
        markFinished(removed, 1);
        removedHarness.clock.addAndGet(TermuxPropertyConstants.DEFAULT_IVALUE_TERMINAL_EXIT_RETAIN_MS);
        removedHarness.client.onSessionFinished(removed);
        Assert.assertEquals(0, removedHarness.service.getTermuxSessionsSize());
        Assert.assertTrue(removedHarness.activity.isFinishing());
    }

    @Test
    public void configuredExitRetainThresholdIsRespectedAtBoundary() throws Exception {
        TerminalTestProperties.setProperty(mProperties,
            TermuxPropertyConstants.KEY_TERMINAL_EXIT_RETAIN_MS, "800");

        Harness retainedHarness = new Harness();
        TerminalSession retained = retainedHarness.newSession(retainedHarness.client);
        retainedHarness.addSession(retained, false);
        markFinished(retained, 1);
        retainedHarness.clock.addAndGet(799);
        retainedHarness.client.onSessionFinished(retained);
        Assert.assertEquals(1, retainedHarness.service.getTermuxSessionsSize());

        Harness removedHarness = new Harness();
        TerminalSession removed = removedHarness.newSession(removedHarness.client);
        removedHarness.addSession(removed, false);
        markFinished(removed, 1);
        removedHarness.clock.addAndGet(800);
        removedHarness.client.onSessionFinished(removed);
        Assert.assertEquals(0, removedHarness.service.getTermuxSessionsSize());
        Assert.assertTrue(removedHarness.activity.isFinishing());
    }

    @Test
    public void zeroExitRetainThresholdClosesImmediatelyWithoutRetention() throws Exception {
        TerminalTestProperties.setProperty(mProperties,
            TermuxPropertyConstants.KEY_TERMINAL_EXIT_RETAIN_MS, "0");
        Harness harness = new Harness();
        TerminalSession session = harness.newSession(harness.client);
        harness.addSession(session, false);
        attachCurrentSession(harness.activity, session);
        markFinished(session, 1);

        harness.client.onSessionFinished(session);

        Assert.assertEquals(0, harness.service.getTermuxSessionsSize());
        Assert.assertTrue(harness.activity.isFinishing());
    }

    @Test
    public void invalidOrNegativeExitRetainThresholdFallsBackToDefault() throws Exception {
        for (String value : new String[]{"not-a-number", "-1", "60001"}) {
            TerminalTestProperties.setProperty(mProperties,
                TermuxPropertyConstants.KEY_TERMINAL_EXIT_RETAIN_MS, value);
            Assert.assertEquals(value,
                TermuxPropertyConstants.DEFAULT_IVALUE_TERMINAL_EXIT_RETAIN_MS,
                mProperties.getTerminalExitRetainMs());

            Harness harness = new Harness();
            TerminalSession session = harness.newSession(harness.client);
            harness.addSession(session, false);
            markFinished(session, 1);
            harness.clock.addAndGet(100);
            harness.client.onSessionFinished(session);
            Assert.assertEquals(value, 1, harness.service.getTermuxSessionsSize());
        }
    }

    @Test
    public void earlyExitWithZeroOrInterruptStatusRetainsFinishedSession() throws Exception {
        for (int status : new int[]{0, 130}) {
            Harness harness = new Harness();
            TerminalSession session = harness.newSession(harness.client);
            harness.addSession(session, false);
            attachCurrentSession(harness.activity, session);
            markFinished(session, status);
            harness.clock.addAndGet(100);

            harness.client.onSessionFinished(session);

            Assert.assertEquals("exit status " + status, 1, harness.service.getTermuxSessionsSize());
            Assert.assertSame("exit status " + status, session, harness.activity.getCurrentSession());
            Assert.assertFalse("exit status " + status, harness.activity.isFinishing());
        }
    }

    @Test
    public void lateExitWithZeroOrInterruptStatusAutoCloses() throws Exception {
        for (int status : new int[]{0, 130}) {
            Harness harness = new Harness();
            TerminalSession session = harness.newSession(harness.client);
            harness.addSession(session, false);
            attachCurrentSession(harness.activity, session);
            markFinished(session, status);
            harness.clock.addAndGet(TermuxPropertyConstants.DEFAULT_IVALUE_TERMINAL_EXIT_RETAIN_MS);

            harness.client.onSessionFinished(session);

            Assert.assertEquals("exit status " + status, 0, harness.service.getTermuxSessionsSize());
            Assert.assertTrue("exit status " + status, harness.activity.isFinishing());
        }
    }

    @Test
    public void pluginPendingResultStillClosesImmediatelyOnEarlyExit() throws Exception {
        Harness harness = new Harness();
        RecordingSessionClient client = new RecordingSessionClient(harness.activity);
        TerminalSession session = harness.newSession(client);
        harness.addSession(session, true);
        attachCurrentSession(harness.activity, session);
        markFinished(session, 1);
        harness.clock.addAndGet(100);

        client.onSessionFinished(session);

        Assert.assertEquals(Arrays.asList(session), client.closed);
    }

    @Test
    public void closeSessionRollsCurrentToClampedIndex() throws Exception {
        Harness harness = new Harness();
        TerminalSession first = harness.newSession(harness.client);
        TerminalSession middle = harness.newSession(harness.client);
        TerminalSession last = harness.newSession(harness.client);
        harness.addSession(first, false);
        harness.addSession(middle, false);
        harness.addSession(last, false);
        attachCurrentSession(harness.activity, last);
        markFinished(last, 0);

        harness.client.closeSession(last);

        Assert.assertEquals(2, harness.service.getTermuxSessionsSize());
        Assert.assertSame(first, harness.service.getTermuxSession(0).getTerminalSession());
        Assert.assertSame(middle, harness.service.getTermuxSession(1).getTerminalSession());
        Assert.assertSame(middle, harness.activity.getCurrentSession());
        Assert.assertFalse(harness.activity.isFinishing());
    }

    @Test
    public void nonCurrentFinishedSessionDoesNotSwitchCurrentSession() throws Exception {
        Harness harness = new Harness();
        TerminalSession finished = harness.newSession(harness.client);
        TerminalSession middle = harness.newSession(harness.client);
        TerminalSession current = harness.newSession(harness.client);
        harness.addSession(finished, false);
        harness.addSession(middle, false);
        harness.addSession(current, false);
        attachCurrentSession(harness.activity, current);
        markFinished(finished, 1);
        harness.clock.addAndGet(600);

        harness.client.onSessionFinished(finished);

        Assert.assertEquals(2, harness.service.getTermuxSessionsSize());
        Assert.assertSame(middle, harness.service.getTermuxSession(0).getTerminalSession());
        Assert.assertSame(current, harness.service.getTermuxSession(1).getTerminalSession());
        Assert.assertSame(current, harness.activity.getCurrentSession());
        Assert.assertFalse(harness.activity.isFinishing());
        Assert.assertTrue(ShadowToast.getTextOfLatestToast().contains("exited"));
    }

    @Test
    public void leanbackKeepsSingleFinishedSessionVisible() throws Exception {
        Harness harness = new Harness();
        Shadows.shadowOf(harness.activity.getPackageManager())
            .setSystemFeature(PackageManager.FEATURE_LEANBACK, true);
        RecordingSessionClient client = new RecordingSessionClient(harness.activity);
        TerminalSession session = harness.newSession(client);
        harness.addSession(session, false);
        markFinished(session, 1);
        harness.clock.addAndGet(600);

        client.onSessionFinished(session);

        Assert.assertTrue(client.closed.isEmpty());
    }

    @Test
    public void leanbackClosesFinishedSessionWhenAnotherRemains() throws Exception {
        Harness harness = new Harness();
        Shadows.shadowOf(harness.activity.getPackageManager())
            .setSystemFeature(PackageManager.FEATURE_LEANBACK, true);
        RecordingSessionClient client = new RecordingSessionClient(harness.activity);
        TerminalSession finished = harness.newSession(client);
        TerminalSession other = harness.newSession(client);
        harness.addSession(finished, false);
        harness.addSession(other, false);
        markFinished(finished, 1);
        harness.clock.addAndGet(600);

        client.onSessionFinished(finished);

        Assert.assertEquals(Arrays.asList(finished), client.closed);
    }

    @Test
    public void leanbackPluginPendingClosesFinishedSession() throws Exception {
        Harness harness = new Harness();
        Shadows.shadowOf(harness.activity.getPackageManager())
            .setSystemFeature(PackageManager.FEATURE_LEANBACK, true);
        RecordingSessionClient client = new RecordingSessionClient(harness.activity);
        TerminalSession session = harness.newSession(client);
        harness.addSession(session, true);
        markFinished(session, 1);
        harness.clock.addAndGet(100);

        client.onSessionFinished(session);

        Assert.assertEquals(Arrays.asList(session), client.closed);
    }

    @Test
    public void wantsToStopFinishesActivityWithoutRemovingSession() throws Exception {
        Harness harness = new Harness();
        TerminalSession session = harness.newSession(harness.client);
        harness.addSession(session, false);
        markFinished(session, 1);
        setField(TermuxService.class, harness.service, "mWantsToStop", true);

        harness.client.onSessionFinished(session);

        Assert.assertTrue(harness.activity.isFinishing());
        Assert.assertEquals(1, harness.service.getTermuxSessionsSize());
    }

}
