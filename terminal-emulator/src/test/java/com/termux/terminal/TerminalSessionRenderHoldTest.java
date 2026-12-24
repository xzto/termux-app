package com.termux.terminal;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import junit.framework.TestCase;

public class TerminalSessionRenderHoldTest extends TestCase {

    private static final class NullOutput extends TerminalOutput {
        @Override public void write(byte[] data, int offset, int count) { }
        @Override public void titleChanged(String oldTitle, String newTitle) { }
        @Override public void onCopyTextToClipboard(String text) { }
        @Override public void onPasteTextFromClipboard() { }
        @Override public void onBell() { }
        @Override public void onColorsChanged() { }
    }

    private static final class FakeBackend implements SessionBackend {
        boolean renderHeld;
        int closes;
        int completes;

        @Override public void feed(byte[] bytes, int length) { }
        @Override public void resize(int columns, int rows, int cellWidth, int cellHeight) { }
        @Override public void reset() { renderHeld = false; }
        @Override public void updateTerminalSessionClient(TerminalSessionClient client) { }
        @Override public String getTitle() { return null; }
        @Override public boolean isRenderHeld() { return renderHeld; }
        @Override public TerminalEmulator getEmulator() { return null; }
        @Override public TerminalViewport getViewport() { return null; }
        @Override public SessionFrame getFrame() { return null; }
        @Override public byte[] drainReplies() { return new byte[0]; }
        @Override public void complete(int exitStatus) { completes++; }
        @Override public void close() { closes++; }
    }

    private static final class OpenSession {
        final List<Boolean> holdEvents = new ArrayList<>();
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
                    if ("onRenderHoldChanged".equals(method.getName())) {
                        TerminalSession changed = (TerminalSession) args[0];
                        boolean held = (Boolean) args[1];
                        assertEquals(held, changed.isRenderHeld());
                        holdEvents.add(held);
                        order.add(held ? "hold" : "wake");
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

        void syncHold(boolean held) {
            backend.renderHeld = held;
            session.updateSize(80, 24, 8, 16);
        }
    }

    public void testHoldTransitionsNotifyOnce() {
        OpenSession open = new OpenSession();
        assertFalse(open.session.isRenderHeld());
        assertTrue(open.holdEvents.isEmpty());

        open.syncHold(true);
        assertTrue(open.session.isRenderHeld());
        assertEquals(Arrays.asList(true), open.holdEvents);

        open.session.updateSize(80, 24, 8, 16);
        assertEquals(Arrays.asList(true), open.holdEvents);

        open.syncHold(false);
        assertFalse(open.session.isRenderHeld());
        assertEquals(Arrays.asList(true, false), open.holdEvents);

        open.syncHold(true);
        assertEquals(Arrays.asList(true, false, true), open.holdEvents);
    }

    public void testResetReleasesHold() {
        OpenSession open = new OpenSession();
        open.syncHold(true);

        open.session.reset();
        assertFalse(open.session.isRenderHeld());
        assertEquals(Arrays.asList(true, false), open.holdEvents);
    }

    public void testProcessExitAndCloseWakeHeldFrame() throws Exception {
        OpenSession open = new OpenSession();
        open.syncHold(true);

        Method exit = TerminalSession.class.getDeclaredMethod("handleExperimentalExit", int.class);
        exit.setAccessible(true);
        exit.invoke(open.session, 0);

        assertFalse(open.session.isRenderHeld());
        assertEquals(Arrays.asList(true, false), open.holdEvents);
        assertEquals(1, open.backend.completes);
        assertEquals(1, open.backend.closes);
        assertEquals(1, open.finishes.get());
        assertTrue(open.order.indexOf("wake") < open.order.indexOf("finish"));
    }

    public void testJavaBackendNeverHolds() {
        JavaSessionBackend backend = new JavaSessionBackend(new NullOutput(), 10, 4, 8, 16, 10, null);
        try {
            byte[] bytes = "\033[?2026h".getBytes(StandardCharsets.UTF_8);
            backend.feed(bytes, bytes.length);
            assertFalse(backend.isRenderHeld());
            backend.reset();
            assertFalse(backend.isRenderHeld());
            backend.complete(0);
            assertFalse(backend.isRenderHeld());
        } finally {
            backend.close();
        }
        assertFalse(backend.isRenderHeld());

        TerminalSession session = new TerminalSession("/system/bin/sh", "/",
            new String[]{"/system/bin/sh"}, new String[0], 10, null);
        assertFalse(session.isRenderHeld());
    }
}
