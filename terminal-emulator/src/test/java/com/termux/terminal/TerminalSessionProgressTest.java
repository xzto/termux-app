package com.termux.terminal;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import junit.framework.TestCase;

public class TerminalSessionProgressTest extends TestCase {

    private static final class NullOutput extends TerminalOutput {
        @Override public void write(byte[] data, int offset, int count) { }
        @Override public void titleChanged(String oldTitle, String newTitle) { }
        @Override public void onCopyTextToClipboard(String text) { }
        @Override public void onPasteTextFromClipboard() { }
        @Override public void onBell() { }
        @Override public void onColorsChanged() { }
    }

    private static final class FakeBackend implements SessionBackend {
        TerminalProgress progress = TerminalProgress.NONE;
        int closes;

        @Override public void feed(byte[] bytes, int length) { }
        @Override public void resize(int columns, int rows, int cellWidth, int cellHeight) { }
        @Override public void reset() { }
        @Override public void updateTerminalSessionClient(TerminalSessionClient client) { }
        @Override public String getTitle() { return null; }
        @Override public TerminalProgress getProgress() { return progress; }
        @Override public TerminalEmulator getEmulator() { return null; }
        @Override public TerminalViewport getViewport() { return null; }
        @Override public SessionFrame getFrame() { return null; }
        @Override public byte[] drainReplies() { return new byte[0]; }
        @Override public void complete(int exitStatus) { }
        @Override public void close() { closes++; }
    }

    private static final class OpenSession {
        final List<TerminalProgress> progressEvents = new ArrayList<>();
        final List<String> order = new ArrayList<>();
        final AtomicInteger finishes = new AtomicInteger();
        final FakeBackend backend;
        final TerminalSession session;

        OpenSession() {
            backend = new FakeBackend();
            TerminalSessionClient client = (TerminalSessionClient) Proxy.newProxyInstance(
                TerminalSessionClient.class.getClassLoader(),
                new Class<?>[]{TerminalSessionClient.class},
                (proxy, method, args) -> {
                    if ("onProgressChanged".equals(method.getName())) {
                        TerminalSession changed = (TerminalSession) args[0];
                        progressEvents.add(changed.getProgress());
                        order.add("progress");
                    } else if ("onSessionFinished".equals(method.getName())) {
                        finishes.incrementAndGet();
                        order.add("finish");
                    }
                    if (method.getReturnType() == boolean.class) return false;
                    if (method.getReturnType() == int.class) return 0;
                    if (method.getReturnType() == Integer.class) return null;
                    return null;
                });
            session = new TerminalSession("/system/bin/sh", "/",
                new String[]{"/system/bin/sh"}, new String[0], 10, client,
                (output, columns, rows, cellWidth, cellHeight, transcriptRows, sessionClient) -> backend);
            try {
                session.updateSize(80, 24, 8, 16);
                fail("Native spawn must fail in JVM unit tests");
            } catch (RuntimeException | Error expected) {
                // Expected before the fake backend can be used without a PTY.
            }
            session.mBackendClosed = false;
            session.mOutboundSink = (data, offset, count) -> ByteQueue.OfferResult.ACCEPTED;
            session.mShellPid = 1234;
            backend.closes = 0;
        }

        void resizeToSync(TerminalProgress next) {
            backend.progress = next;
            session.updateSize(80, 24, 8, 16);
        }
    }

    private static void assertProgress(TerminalProgress.State state, int percent, TerminalProgress progress) {
        assertEquals(state, progress.getState());
        assertEquals(percent, progress.getPercent());
        assertEquals(state != TerminalProgress.State.REMOVE, progress.isActive());
    }

    public void testBridgeStateMappingAndClamping() {
        assertSame(TerminalProgress.NONE, TerminalProgress.fromBridge(0, 42, true));
        assertSame(TerminalProgress.NONE, TerminalProgress.fromBridge(1, 42, false));
        assertSame(TerminalProgress.NONE, TerminalProgress.fromBridge(9, 42, true));
        assertSame(TerminalProgress.NONE, TerminalProgress.of(null, 50));
        assertSame(TerminalProgress.NONE, TerminalProgress.of(TerminalProgress.State.REMOVE, 50));

        assertProgress(TerminalProgress.State.NORMAL, 42, TerminalProgress.fromBridge(1, 42, true));
        assertProgress(TerminalProgress.State.ERROR, 7, TerminalProgress.fromBridge(2, 7, true));
        assertProgress(TerminalProgress.State.INDETERMINATE, 0, TerminalProgress.fromBridge(3, -1, true));
        assertProgress(TerminalProgress.State.PAUSED, 75, TerminalProgress.fromBridge(4, 75, true));
        assertProgress(TerminalProgress.State.NORMAL, 0, TerminalProgress.of(TerminalProgress.State.NORMAL, -5));
        assertProgress(TerminalProgress.State.ERROR, 100, TerminalProgress.of(TerminalProgress.State.ERROR, 150));
    }

    public void testSessionPublishesProgressChangesOnce() {
        OpenSession open = new OpenSession();
        assertSame(TerminalProgress.NONE, open.session.getProgress());
        assertTrue(open.progressEvents.isEmpty());

        TerminalProgress normal = TerminalProgress.of(TerminalProgress.State.NORMAL, 42);
        open.resizeToSync(normal);
        assertEquals(normal, open.session.getProgress());
        assertEquals(Arrays.asList(normal), open.progressEvents);

        open.session.updateSize(80, 24, 8, 16);
        assertEquals(Arrays.asList(normal), open.progressEvents);

        TerminalProgress paused = TerminalProgress.of(TerminalProgress.State.PAUSED, 75);
        open.resizeToSync(paused);
        assertEquals(paused, open.session.getProgress());
        assertEquals(Arrays.asList(normal, paused), open.progressEvents);
    }

    public void testResetAndRemovalClearProgress() {
        OpenSession open = new OpenSession();
        TerminalProgress normal = TerminalProgress.of(TerminalProgress.State.NORMAL, 42);
        open.resizeToSync(normal);

        // The session clears even if the backend leaves its last report behind.
        open.session.reset();
        assertSame(TerminalProgress.NONE, open.session.getProgress());
        assertEquals(Arrays.asList(normal, TerminalProgress.NONE), open.progressEvents);

        open.resizeToSync(TerminalProgress.of(TerminalProgress.State.ERROR, 100));
        open.session.clearProgress();
        assertSame(TerminalProgress.NONE, open.session.getProgress());
        int events = open.progressEvents.size();
        open.session.clearProgress();
        assertEquals(events, open.progressEvents.size());
    }

    public void testProcessCloseClearsProgressBeforeFinished() throws Exception {
        OpenSession open = new OpenSession();
        TerminalProgress normal = TerminalProgress.of(TerminalProgress.State.NORMAL, 42);
        open.resizeToSync(normal);

        Method exit = TerminalSession.class.getDeclaredMethod("handleExperimentalExit", int.class);
        exit.setAccessible(true);
        exit.invoke(open.session, 0);

        assertSame(TerminalProgress.NONE, open.session.getProgress());
        assertEquals(Arrays.asList(normal, TerminalProgress.NONE), open.progressEvents);
        assertEquals(1, open.backend.closes);
        assertEquals(1, open.finishes.get());
        assertEquals("progress", open.order.get(open.order.size() - 2));
        assertEquals("finish", open.order.get(open.order.size() - 1));
    }

    public void testJavaBackendNeverReportsProgress() {
        JavaSessionBackend backend = new JavaSessionBackend(new NullOutput(), 10, 4, 8, 16, 10, null);
        try {
            byte[] bytes = "\033]9;4;1;42\007\033]9;4;3\033\\".getBytes(StandardCharsets.UTF_8);
            backend.feed(bytes, bytes.length);
            assertSame(TerminalProgress.NONE, backend.getProgress());
            backend.reset();
            assertSame(TerminalProgress.NONE, backend.getProgress());
            backend.complete(0);
        } finally {
            backend.close();
        }
        assertSame(TerminalProgress.NONE, backend.getProgress());

        TerminalSession session = new TerminalSession("/system/bin/sh", "/",
            new String[]{"/system/bin/sh"}, new String[0], 10, null);
        assertSame(TerminalProgress.NONE, session.getProgress());
        session.clearProgress();
    }

}
