package com.termux.terminal;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import junit.framework.TestCase;

public class TerminalSessionLifetimeTest extends TestCase {

    private static final class FakeBackend implements SessionBackend {
        int completedStatus = Integer.MIN_VALUE;
        int closes;
        int fedBytes;
        Runnable onFeed;

        @Override public void feed(byte[] bytes, int length) {
            fedBytes += length;
            if (onFeed != null) onFeed.run();
        }
        @Override public void resize(int columns, int rows, int cellWidth, int cellHeight) { }
        @Override public void reset() { }
        @Override public void updateTerminalSessionClient(TerminalSessionClient client) { }
        @Override public String getTitle() { return null; }
        @Override public TerminalViewport getViewport() { return null; }
        @Override public SessionFrame getFrame() { return null; }
        @Override public byte[] drainReplies() { return new byte[0]; }
        @Override public void complete(int exitStatus) { completedStatus = exitStatus; }
        @Override public void close() { closes++; }
    }

    private static TerminalSession newHostSession(FakeBackend backend, AtomicInteger finishes, long[] now) throws Exception {
        TerminalSessionClient client = (TerminalSessionClient) Proxy.newProxyInstance(
            TerminalSessionClient.class.getClassLoader(),
            new Class<?>[]{TerminalSessionClient.class},
            (proxy, method, args) -> {
                if ("onSessionFinished".equals(method.getName())) finishes.incrementAndGet();
                if (method.getReturnType() == boolean.class) return false;
                if (method.getReturnType() == int.class) return 0;
                return null;
            });
        TerminalSession session = new TerminalSession("/system/bin/sh", "/",
            new String[]{"/system/bin/sh"}, new String[0], 10, client,
            (output, columns, rows, cellWidth, cellHeight, transcriptRows, sessionClient) -> backend,
            () -> now[0]);
        boolean spawned = true;
        try {
            session.updateSize(80, 24, 8, 16);
        } catch (RuntimeException | LinkageError expected) {
            // Expected JNI class-init/spawn failure before the fake backend can be used without a PTY.
            spawned = false;
        }
        assertFalse("Native spawn must fail in JVM unit tests", spawned);
        session.mBackendClosed = false;
        session.mOutboundSink = (data, offset, count) -> ByteQueue.OfferResult.ACCEPTED;
        session.mShellPid = 1234;
        backend.closes = 0;
        return session;
    }

    private static void invokeExit(TerminalSession session, int exitCode) throws Exception {
        Method exit = TerminalSession.class.getDeclaredMethod("handleExperimentalExit", int.class);
        exit.setAccessible(true);
        exit.invoke(session, exitCode);
    }

    public void testProcessLifetimeAndCompletionUseInjectedClock() throws Exception {
        FakeBackend backend = new FakeBackend();
        AtomicInteger finishes = new AtomicInteger();
        long[] now = new long[]{1000};
        TerminalSession session = newHostSession(backend, finishes, now);

        now[0] = 1100;
        invokeExit(session, 1);

        assertEquals(1, backend.completedStatus);
        assertEquals(1, backend.closes);
        assertEquals(1, finishes.get());
        assertEquals(100, session.getProcessLifetimeMs());

        now[0] = 5000;
        assertEquals(100, session.getProcessLifetimeMs());
    }

    public void testExitTimeIsStampedAtReapBeforeDrainDelay() throws Exception {
        FakeBackend backend = new FakeBackend();
        AtomicInteger finishes = new AtomicInteger();
        long[] now = new long[]{1000};
        TerminalSession session = newHostSession(backend, finishes, now);
        backend.onFeed = () -> now[0] += 4000;

        now[0] = 1100;
        session.markProcessReaped();
        now[0] = 2000;
        assertEquals(ByteQueue.OfferResult.ACCEPTED,
            session.mProcessToTerminalIOQueue.offer(new byte[]{'a'}, 0, 1));

        invokeExit(session, 1);

        assertEquals(1, backend.fedBytes);
        assertEquals(1, finishes.get());
        assertEquals(100, session.getProcessLifetimeMs());
        now[0] = 9000;
        assertEquals(100, session.getProcessLifetimeMs());
    }

    public void testCompletionTextKeepsStartupErrorBufferReadable() {
        assertEquals("\r\n[Process completed - press Enter]",
            new String(SessionBackend.completionText(0), StandardCharsets.UTF_8));
        assertEquals("\r\n[Process completed (code 1) - press Enter]",
            new String(SessionBackend.completionText(1), StandardCharsets.UTF_8));
        assertEquals("\r\n[Process completed (code 130) - press Enter]",
            new String(SessionBackend.completionText(130), StandardCharsets.UTF_8));
    }

}
