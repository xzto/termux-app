package com.termux.terminal;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import junit.framework.TestCase;

public class TerminalSessionResizeWindowTest extends TestCase {

    private static final class NullOutput extends TerminalOutput {
        @Override public void write(byte[] data, int offset, int count) { }
        @Override public void titleChanged(String oldTitle, String newTitle) { }
        @Override public void onCopyTextToClipboard(String text) { }
        @Override public void onPasteTextFromClipboard() { }
        @Override public void onBell() { }
        @Override public void onColorsChanged() { }
    }

    private static final class FakeBackend implements SessionBackend {
        final List<int[]> resizes = new ArrayList<>();
        boolean resizeWindowEnabled;
        int[] pendingResize;
        int[] enqueueOnResize;
        boolean throwOnResize;
        boolean resizeThenThrow;
        int columns = 80;
        int rows = 24;
        int cellWidth = 8;
        int cellHeight = 16;
        int resets;
        int closes;

        void enqueue(int rows, int columns) {
            pendingResize = new int[]{rows, columns};
        }

        @Override public void feed(byte[] bytes, int length) { }

        @Override public void resize(int columns, int rows, int cellWidth, int cellHeight) {
            resizes.add(new int[]{columns, rows, cellWidth, cellHeight});
            if (enqueueOnResize != null) {
                pendingResize = enqueueOnResize;
                enqueueOnResize = null;
            }
            if (throwOnResize && !resizeThenThrow) throw new IllegalStateException("resize failed");
            this.columns = columns;
            this.rows = rows;
            this.cellWidth = cellWidth;
            this.cellHeight = cellHeight;
            if (throwOnResize) throw new IllegalStateException("resize failed");
        }

        @Override public void reset() {
            resets++;
        }

        @Override public void updateTerminalSessionClient(TerminalSessionClient client) { }

        @Override public void setResizeWindowEnabled(boolean enabled) {
            resizeWindowEnabled = enabled;
            if (!enabled) pendingResize = null;
        }

        @Override public int[] takeResizeRequest() {
            if (pendingResize == null) return null;
            int[] request = pendingResize;
            pendingResize = null;
            return request;
        }

        @Override public String getTitle() { return null; }
        @Override public TerminalEmulator getEmulator() { return null; }
        @Override public TerminalViewport getViewport() {
            return (TerminalViewport) Proxy.newProxyInstance(
                TerminalViewport.class.getClassLoader(),
                new Class<?>[]{TerminalViewport.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getColumns")) return columns;
                    if (method.getName().equals("getRows")) return rows;
                    if (method.getReturnType() == boolean.class) return false;
                    if (method.getReturnType() == int.class) return 0;
                    return null;
                });
        }
        @Override public SessionFrame getFrame() { return null; }
        @Override public byte[] drainReplies() { return new byte[0]; }
        @Override public void complete(int exitStatus) { }

        @Override public void close() {
            closes++;
            pendingResize = null;
        }
    }

    private static final class FakeTransport implements SessionTransport {
        final List<int[]> resizes = new ArrayList<>();

        @Override public void start() { }
        @Override public ByteQueue.OfferResult offer(byte[] bytes, int offset, int count) {
            return ByteQueue.OfferResult.ACCEPTED;
        }
        @Override public boolean resize(int rows, int cols, int cellWidth, int cellHeight) {
            resizes.add(new int[]{rows, cols, cellWidth, cellHeight});
            return true;
        }
        @Override public void onInboundConsumed() { }
        @Override public void close() { }
    }

    private static final class OpenSession {
        final TerminalSession session;
        final FakeBackend backend;

        OpenSession() {
            backend = new FakeBackend();
            TerminalSessionClient client = (TerminalSessionClient) Proxy.newProxyInstance(
                TerminalSessionClient.class.getClassLoader(),
                new Class<?>[]{TerminalSessionClient.class},
                (proxy, method, args) -> {
                    if (method.getReturnType() == boolean.class) return false;
                    if (method.getReturnType() == int.class) return 0;
                    return null;
                });
            session = new TerminalSession("/system/bin/sh", "/",
                new String[]{"/system/bin/sh"}, new String[0], 10, client,
                (output, columns, rows, cellWidth, cellHeight, transcriptRows, sessionClient) -> {
                    backend.columns = columns;
                    backend.rows = rows;
                    backend.cellWidth = cellWidth;
                    backend.cellHeight = cellHeight;
                    return backend;
                });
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

        void enable() {
            session.setResizeWindowEnabled(true);
        }

        void syncEnabled() {
            // Re-applying the enabled policy drains pending backend state without resizing first.
            session.setResizeWindowEnabled(true);
        }
    }

    public void testDisabledByDefaultDiscardsRequests() {
        OpenSession open = new OpenSession();
        assertFalse(open.backend.resizeWindowEnabled);
        open.backend.enqueue(30, 100);
        open.session.setColorScheme(true);
        assertTrue(open.backend.resizes.isEmpty());
        assertNull(open.backend.pendingResize);
    }

    public void testEnabledAppliesValidRequest() {
        OpenSession open = new OpenSession();
        open.enable();
        assertTrue(open.backend.resizeWindowEnabled);

        open.backend.enqueue(30, 100);
        open.syncEnabled();
        assertEquals(1, open.backend.resizes.size());
        assertArrayEquals(new int[]{100, 30, 8, 16}, open.backend.resizes.get(0));
        assertNull(open.backend.pendingResize);
    }

    public void testZeroKeepsCurrentAxisAndSameHeightIsNoOp() {
        OpenSession open = new OpenSession();
        open.enable();

        open.backend.enqueue(0, 120);
        open.syncEnabled();
        assertArrayEquals(new int[]{120, 24, 8, 16}, open.backend.resizes.get(0));

        open.backend.enqueue(30, 0);
        open.syncEnabled();
        assertArrayEquals(new int[]{120, 30, 8, 16}, open.backend.resizes.get(1));

        open.backend.enqueue(0, 0);
        open.syncEnabled();
        open.backend.enqueue(30, 120);
        open.syncEnabled();
        assertEquals(2, open.backend.resizes.size());
    }

    public void testNegativeAndMalformedRequestsAreIgnored() {
        OpenSession open = new OpenSession();
        open.enable();

        open.backend.enqueue(-1, 100);
        open.syncEnabled();
        open.backend.enqueue(30, -2);
        open.syncEnabled();
        open.backend.pendingResize = new int[]{30};
        open.syncEnabled();
        open.backend.pendingResize = new int[]{30, 100, 1};
        open.syncEnabled();
        assertTrue(open.backend.resizes.isEmpty());

        open.backend.enqueue(1, 1);
        open.syncEnabled();
        assertArrayEquals(new int[]{1, 1, 8, 16}, open.backend.resizes.get(0));
    }

    public void testExtremeRequestsAreClamped() {
        OpenSession open = new OpenSession();
        open.enable();

        open.backend.enqueue(Integer.MAX_VALUE, 9999);
        open.syncEnabled();
        assertArrayEquals(new int[]{512, 512, 8, 16}, open.backend.resizes.get(0));
    }

    public void testStoppedSessionRequestedIgnoredAndDrained() {
        OpenSession open = new OpenSession();
        open.enable();
        open.session.mShellPid = 0;
        open.backend.enqueue(30, 100);
        open.syncEnabled();
        assertTrue(open.backend.resizes.isEmpty());
        assertNull(open.backend.pendingResize);
    }

    public void testReentrantRequestWhileApplyingIsDiscarded() {
        OpenSession open = new OpenSession();
        open.enable();
        open.backend.enqueueOnResize = new int[]{10, 10};
        open.backend.enqueue(30, 100);
        open.syncEnabled();
        assertEquals(1, open.backend.resizes.size());
        assertArrayEquals(new int[]{100, 30, 8, 16}, open.backend.resizes.get(0));
        assertNull(open.backend.pendingResize);
    }

    public void testFailedApplyIsIgnoredWithoutChangingCurrentSize() {
        OpenSession open = new OpenSession();
        open.enable();
        open.backend.throwOnResize = true;
        open.backend.enqueue(30, 100);
        open.syncEnabled();
        assertEquals(1, open.backend.resizes.size());
        assertNull(open.backend.pendingResize);

        // The failed request must not have advanced the retained current dimensions.
        open.backend.throwOnResize = false;
        open.backend.enqueue(0, 120);
        open.syncEnabled();
        assertArrayEquals(new int[]{120, 24, 8, 16}, open.backend.resizes.get(1));
    }

    public void testInvalidUpdateSizeIsRejectedBeforeBackendOrTransport() {
        OpenSession open = new OpenSession();
        open.enable();
        int before = open.backend.resizes.size();
        int[][] invalid = {{0, 24}, {80, 0}, {513, 24}, {80, 513}};
        for (int[] size : invalid) {
            try {
                open.session.updateSize(size[0], size[1], 8, 16);
                fail("Expected invalid dimensions to be rejected: " + Arrays.toString(size));
            } catch (IllegalArgumentException expected) {
                // Validated before touching the backend or transport.
            }
        }
        assertTrue(open.backend.resizes.size() == before);
    }

    public void testBackendResizeThenThrowResyncsSessionToActualGrid() throws Exception {
        OpenSession open = new OpenSession();
        open.enable();
        open.backend.throwOnResize = true;
        open.backend.resizeThenThrow = true;
        open.backend.enqueue(30, 100);
        open.syncEnabled();

        assertEquals(1, open.backend.resizes.size());
        assertEquals(100, open.backend.columns);
        assertEquals(30, open.backend.rows);
        assertEquals(100, readIntField(open.session, "mColumns"));
        assertEquals(30, readIntField(open.session, "mRows"));
        assertEquals(8, readIntField(open.session, "mCellWidthPixels"));
        assertEquals(16, readIntField(open.session, "mCellHeightPixels"));
        assertNull(open.backend.pendingResize);

        open.backend.throwOnResize = false;
        open.backend.resizeThenThrow = false;
        open.backend.enqueue(0, 120);
        open.syncEnabled();
        assertArrayEquals(new int[]{120, 30, 8, 16}, open.backend.resizes.get(1));
    }

    public void testOffMainThreadSyncAndPolicyLeaveStateForMainThread() throws Exception {
        OpenSession open = new OpenSession();
        open.enable();
        open.backend.enqueue(30, 100);
        java.lang.reflect.Method sync = TerminalSession.class.getDeclaredMethod("syncResizeRequest");
        sync.setAccessible(true);
        Throwable[] failure = new Throwable[1];
        Thread worker = new Thread(() -> {
            try {
                sync.invoke(open.session);
                open.session.setResizeWindowEnabled(false);
                open.session.clearPendingResizeRequests();
            } catch (Throwable t) {
                failure[0] = t;
            }
        });
        worker.start();
        worker.join();

        assertNull(failure[0]);
        assertTrue(open.backend.resizeWindowEnabled);
        assertTrue(open.backend.resizes.isEmpty());
        assertNotNull(open.backend.pendingResize);

        sync.invoke(open.session);
        assertEquals(1, open.backend.resizes.size());
        assertArrayEquals(new int[]{100, 30, 8, 16}, open.backend.resizes.get(0));
        assertNull(open.backend.pendingResize);
    }

    public void testOffMainThreadClearLeavesPendingRequest() throws Exception {
        OpenSession open = new OpenSession();
        open.enable();
        open.backend.enqueue(30, 100);
        Throwable[] failure = new Throwable[1];
        Thread worker = new Thread(() -> {
            try {
                open.session.clearPendingResizeRequests();
            } catch (Throwable t) {
                failure[0] = t;
            }
        });
        worker.start();
        worker.join();

        assertNull(failure[0]);
        assertNotNull(open.backend.pendingResize);
        open.session.clearPendingResizeRequests();
        assertNull(open.backend.pendingResize);
        open.syncEnabled();
        assertTrue(open.backend.resizes.isEmpty());
    }

    public void testPreMutationBackendFailureKeepsOldCellDimensionsAndTransportAgrees() throws Exception {
        OpenSession open = new OpenSession();
        open.enable();
        FakeTransport transport = new FakeTransport();
        setField(open.session, "mTransport", transport);
        open.backend.throwOnResize = true;
        open.backend.resizeThenThrow = false;

        try {
            open.session.updateSize(100, 30, 10, 20);
            fail("Expected backend resize failure");
        } catch (IllegalStateException expected) {
            // Expected before the backend mutates its grid.
        }

        assertEquals(80, readIntField(open.session, "mColumns"));
        assertEquals(24, readIntField(open.session, "mRows"));
        assertEquals(8, readIntField(open.session, "mCellWidthPixels"));
        assertEquals(16, readIntField(open.session, "mCellHeightPixels"));
        assertEquals(80, open.backend.columns);
        assertEquals(24, open.backend.rows);
        assertEquals(8, open.backend.cellWidth);
        assertEquals(16, open.backend.cellHeight);
        assertEquals(1, transport.resizes.size());
        assertArrayEquals(new int[]{24, 80, 8, 16}, transport.resizes.get(0));

        open.backend.resizeThenThrow = true;
        try {
            open.session.updateSize(120, 40, 12, 24);
            fail("Expected backend resize failure");
        } catch (IllegalStateException expected) {
            // Expected after the backend mutated its grid.
        }

        assertEquals(120, readIntField(open.session, "mColumns"));
        assertEquals(40, readIntField(open.session, "mRows"));
        assertEquals(12, readIntField(open.session, "mCellWidthPixels"));
        assertEquals(24, readIntField(open.session, "mCellHeightPixels"));
        assertEquals(120, open.backend.columns);
        assertEquals(40, open.backend.rows);
        assertEquals(12, open.backend.cellWidth);
        assertEquals(24, open.backend.cellHeight);
        assertEquals(2, transport.resizes.size());
        assertArrayEquals(new int[]{40, 120, 12, 24}, transport.resizes.get(1));
    }

    public void testResetKeepsAppliedPendingRequestAndSyncsHost() throws Exception {
        OpenSession open = new OpenSession();
        open.enable();
        // Simulate a native resize callback that already resized the grid before reset.
        open.backend.columns = 100;
        open.backend.rows = 30;
        open.backend.enqueue(30, 100);
        open.session.reset();
        assertEquals(1, open.backend.resets);
        assertNull(open.backend.pendingResize);
        assertEquals(1, open.backend.resizes.size());
        assertArrayEquals(new int[]{100, 30, 8, 16}, open.backend.resizes.get(0));
        assertEquals(100, readIntField(open.session, "mColumns"));
        assertEquals(30, readIntField(open.session, "mRows"));

        open.backend.enqueue(40, 120);
        open.syncEnabled();
        assertEquals(2, open.backend.resizes.size());
        assertArrayEquals(new int[]{120, 40, 8, 16}, open.backend.resizes.get(1));
    }

    public void testCloseAndExitClearPendingRequest() throws Exception {
        OpenSession open = new OpenSession();
        open.enable();
        open.backend.enqueue(30, 100);
        java.lang.reflect.Method exit = TerminalSession.class.getDeclaredMethod(
            "handleExperimentalExit", int.class);
        exit.setAccessible(true);
        exit.invoke(open.session, 0);
        assertEquals(1, open.backend.closes);
        assertTrue(open.backend.resizes.isEmpty());
        assertNull(open.backend.pendingResize);
    }

    public void testExplicitClearAndDisableClearPendingRequest() {
        OpenSession clear = new OpenSession();
        clear.enable();
        clear.backend.enqueue(30, 100);
        clear.session.clearPendingResizeRequests();
        assertNull(clear.backend.pendingResize);
        clear.syncEnabled();
        assertTrue(clear.backend.resizes.isEmpty());

        OpenSession disable = new OpenSession();
        disable.enable();
        disable.backend.enqueue(30, 100);
        disable.session.setResizeWindowEnabled(false);
        assertFalse(disable.backend.resizeWindowEnabled);
        assertNull(disable.backend.pendingResize);
        disable.session.setResizeWindowEnabled(true);
        disable.backend.enqueue(30, 100);
        disable.session.setResizeWindowEnabled(false);
        assertTrue(disable.backend.resizes.isEmpty());
    }

    public void testJavaBackendIgnoresResizeWindow() {
        JavaSessionBackend backend = new JavaSessionBackend(
            new NullOutput(), 80, 24, 8, 16, 10, null);
        try {
            backend.setResizeWindowEnabled(true);
            assertNull(backend.takeResizeRequest());
            backend.setResizeWindowEnabled(false);
            assertNull(backend.takeResizeRequest());
        } finally {
            backend.close();
        }
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static int readIntField(Object target, String name) throws Exception {
        java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.getInt(target);
    }

    private static void assertArrayEquals(int[] expected, int[] actual) {
        assertTrue("Expected " + Arrays.toString(expected) + " but was " + Arrays.toString(actual),
            Arrays.equals(expected, actual));
    }

}
