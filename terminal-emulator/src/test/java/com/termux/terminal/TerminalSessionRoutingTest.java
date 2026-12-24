package com.termux.terminal;

import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import junit.framework.TestCase;

public class TerminalSessionRoutingTest extends TestCase {

    private static TerminalSessionClient client(AtomicInteger titles, AtomicInteger finishes) {
        return (TerminalSessionClient) Proxy.newProxyInstance(
            TerminalSessionClient.class.getClassLoader(),
            new Class<?>[]{TerminalSessionClient.class},
            (proxy, method, args) -> {
                if ("onTitleChanged".equals(method.getName())) titles.incrementAndGet();
                if ("onSessionFinished".equals(method.getName())) finishes.incrementAndGet();
                if (method.getReturnType() == boolean.class) return false;
                if (method.getReturnType() == int.class) return 0;
                if (method.getReturnType() == Integer.class) return null;
                return null;
            });
    }

    public void testPublicConstructorPreInitializeContract() {
        AtomicInteger titles = new AtomicInteger();
        AtomicInteger finishes = new AtomicInteger();
        TerminalSessionClient client = client(titles, finishes);
        TerminalSession session = new TerminalSession("/system/bin/sh", "/",
            new String[]{"/system/bin/sh"}, new String[0], 10, client);

        assertNull(session.getEmulator());
        assertNull(session.getFrame());
        assertNull(session.getTitle());
        assertEquals(0, session.getPid());
        session.updateTerminalSessionClient(client);
        session.write(new byte[]{1}, 0, 1);
        session.finishIfRunning();
        assertEquals(0, session.getPid());
        assertEquals(0, titles.get());
        assertEquals(0, finishes.get());
    }

    public void testExplicitFactoryConstructorRejectsNull() {
        try {
            new TerminalSession("/system/bin/sh", "/", new String[]{"/system/bin/sh"}, new String[0], 10,
                client(new AtomicInteger(), new AtomicInteger()), null);
            fail("Null backend factory must be rejected");
        } catch (NullPointerException expected) {
            // Explicit factories are never silently replaced with Java.
        }
    }

    public void testInjectedFactoryRunsBeforeSpawnAndOwnsItsFailure() {
        AtomicInteger titles = new AtomicInteger();
        AtomicInteger finishes = new AtomicInteger();
        TerminalSessionClient firstClient = client(titles, finishes);
        TerminalSessionClient secondClient = client(titles, finishes);
        AtomicInteger creates = new AtomicInteger();
        AtomicReference<TerminalSession> output = new AtomicReference<>();
        AtomicReference<TerminalSessionClient> client = new AtomicReference<>();
        SessionBackendFactory factory = (terminalOutput, columns, rows, cellWidth, cellHeight, transcriptRows, sessionClient) -> {
            creates.incrementAndGet();
            output.set((TerminalSession) terminalOutput);
            client.set(sessionClient);
            assertEquals(80, columns);
            assertEquals(24, rows);
            assertEquals(8, cellWidth);
            assertEquals(16, cellHeight);
            assertEquals(Integer.valueOf(10), transcriptRows);
            throw new IllegalStateException("factory failed");
        };

        TerminalSession session = new TerminalSession("/system/bin/sh", "/",
            new String[]{"/system/bin/sh"}, new String[0], 10, firstClient, factory);
        session.updateTerminalSessionClient(secondClient);
        assertEquals(0, creates.get());

        try {
            session.updateSize(80, 24, 8, 16);
            fail("Factory failure must propagate before spawning");
        } catch (IllegalStateException expected) {
            assertEquals("factory failed", expected.getMessage());
        }
        assertEquals(1, creates.get());
        assertSame(session, output.get());
        assertSame(secondClient, client.get());
        assertEquals(0, session.getPid());
        assertNull(session.getFrame());
        assertNull(session.getTitle());
        assertNull(session.getEmulator());
        assertEquals(0, titles.get());
        assertEquals(0, finishes.get());
    }

    public void testSpawnFailureClosesBackendOnceAndRetainsDisplay() {
        AtomicInteger titles = new AtomicInteger();
        AtomicInteger finishes = new AtomicInteger();
        AtomicInteger closes = new AtomicInteger();
        SessionFrame frame = new SessionFrame(new int[]{1, 1, 0, 0, 1, 11, 0, 1, 0, -1, -1});
        SessionBackend backend = new SessionBackend() {
            @Override public void feed(byte[] bytes, int length) { }
            @Override public void resize(int columns, int rows, int cellWidth, int cellHeight) { }
            @Override public void reset() { }
            @Override public void updateTerminalSessionClient(TerminalSessionClient client) { }
            @Override public String getTitle() { return "RETAINED"; }
            @Override public TerminalEmulator getEmulator() { return null; }
            @Override public TerminalViewport getViewport() { return null; }
            @Override public SessionFrame getFrame() { return frame; }
            @Override public byte[] drainReplies() { return new byte[0]; }
            @Override public void complete(int exitStatus) { }
            @Override public void close() { closes.incrementAndGet(); }
        };
        TerminalSession session = new TerminalSession("/system/bin/sh", "/",
            new String[]{"/system/bin/sh"}, new String[0], 10, client(titles, finishes), (o, c, r, w, h, t, cl) -> backend);

        try {
            session.updateSize(80, 24, 8, 16);
            fail("Native spawn must fail in JVM unit tests");
        } catch (RuntimeException | Error expected) {
            // Expected: JNI library is unavailable on the host JVM.
        }
        assertEquals(1, closes.get());
        assertSame(frame, session.getFrame());
        assertEquals("RETAINED", session.getTitle());
        assertNull(session.getEmulator());
        assertEquals(0, titles.get());
        assertEquals(0, finishes.get());
    }

    public void testBackendMutationsDrainRepliesAndTitleEvenOnFailure() {
        AtomicInteger titles = new AtomicInteger();
        AtomicInteger finishes = new AtomicInteger();
        AtomicInteger drains = new AtomicInteger();
        AtomicInteger closes = new AtomicInteger();
        AtomicInteger resets = new AtomicInteger();
        AtomicInteger clientUpdates = new AtomicInteger();
        AtomicReference<TerminalSessionClient> boundClient = new AtomicReference<>();
        int[] lastResize = new int[4];
        SessionFrame frame = new SessionFrame(new int[]{1, 1, 0, 0, 1, 11, 0, 1, 0, -1, -1});
        SessionBackend backend = new SessionBackend() {
            String title = "FIRST";
            @Override public void feed(byte[] bytes, int length) { }
            @Override public void resize(int columns, int rows, int cellWidth, int cellHeight) {
                lastResize[0] = columns;
                lastResize[1] = rows;
                lastResize[2] = cellWidth;
                lastResize[3] = cellHeight;
                title = "SECOND";
                throw new IllegalStateException("resize failed");
            }
            @Override public void reset() {
                resets.incrementAndGet();
                title = "THIRD";
            }
            @Override public void updateTerminalSessionClient(TerminalSessionClient client) {
                clientUpdates.incrementAndGet();
                boundClient.set(client);
            }
            @Override public String getTitle() { return title; }
            @Override public TerminalEmulator getEmulator() { return null; }
            @Override public TerminalViewport getViewport() { return null; }
            @Override public SessionFrame getFrame() { return frame; }
            @Override public byte[] drainReplies() {
                drains.incrementAndGet();
                return new byte[0];
            }
            @Override public void complete(int exitStatus) { }
            @Override public void close() { closes.incrementAndGet(); }
        };
        TerminalSessionClient firstClient = client(titles, finishes);
        TerminalSession session = new TerminalSession("/system/bin/sh", "/",
            new String[]{"/system/bin/sh"}, new String[0], 10, firstClient, (o, c, r, w, h, t, cl) -> backend);

        try {
            session.updateSize(80, 24, 8, 16);
            fail("Native spawn must fail in JVM unit tests");
        } catch (RuntimeException | Error expected) {
            // Expected: JNI library is unavailable on the host JVM.
        }
        assertEquals(1, closes.get());
        assertEquals(0, drains.get());
        assertEquals(0, titles.get());

        try {
            session.updateSize(40, 12, 9, 18);
            fail("Failing backend mutation must propagate");
        } catch (IllegalStateException expected) {
            assertEquals("resize failed", expected.getMessage());
        }
        assertEquals(40, lastResize[0]);
        assertEquals(12, lastResize[1]);
        assertEquals(9, lastResize[2]);
        assertEquals(18, lastResize[3]);
        assertEquals(1, drains.get());
        assertEquals(1, titles.get());

        session.reset();
        assertEquals(1, resets.get());
        assertEquals(2, drains.get());
        assertEquals(2, titles.get());

        TerminalSessionClient secondClient = client(titles, finishes);
        session.updateTerminalSessionClient(secondClient);
        assertEquals(1, clientUpdates.get());
        assertSame(secondClient, boundClient.get());
        assertEquals(3, drains.get());
        assertEquals(2, titles.get());
        assertEquals(1, closes.get());
        assertEquals(0, finishes.get());
        assertEquals("THIRD", session.getTitle());
        assertSame(frame, session.getFrame());
        assertNull(session.getEmulator());
    }

    public void testTransportRejectsInvalidMasterFd() {
        try {
            new PtyTransport(-1, 1, new ByteQueue(16), new SessionOutputQueue(16),
                new PtyTransport.Listener() {
                    @Override public void onInputAvailable() { }
                    @Override public void onProcessReaped() { }
                    @Override public void onProcessExited(int status) { }
                });
            fail("Negative master descriptor must be rejected");
        } catch (IllegalArgumentException expected) {
            // No descriptor was owned, so no cleanup is required.
        }
    }
}
