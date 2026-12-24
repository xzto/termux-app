package com.termux.terminal;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import junit.framework.TestCase;

public class TerminalSessionClipboardTest extends TestCase {

    private static final class NullOutput extends TerminalOutput {
        @Override public void write(byte[] data, int offset, int count) { }
        @Override public void titleChanged(String oldTitle, String newTitle) { }
        @Override public void onCopyTextToClipboard(String text) { }
        @Override public void onPasteTextFromClipboard() { }
        @Override public void onBell() { }
        @Override public void onColorsChanged() { }
    }

    private static final class FakeBackend implements SessionBackend {
        final List<TerminalClipboardCapture> pendingClipboard = new ArrayList<>();
        boolean clipboardResetEvent;
        int closes;

        void enqueue(String content, GhosttyOscProtocol.Terminator terminator) {
            pendingClipboard.add(new TerminalClipboardCapture(
                content.getBytes(StandardCharsets.UTF_8), terminator));
        }

        void enqueue(String content, boolean bel) {
            enqueue(content, bel ? GhosttyOscProtocol.Terminator.BEL : GhosttyOscProtocol.Terminator.ST);
        }

        @Override public void feed(byte[] bytes, int length) { }
        @Override public void resize(int columns, int rows, int cellWidth, int cellHeight) { }
        @Override public void reset() { clipboardResetEvent = true; }
        @Override public void updateTerminalSessionClient(TerminalSessionClient client) { }
        @Override public String getTitle() { return null; }
        @Override public TerminalEmulator getEmulator() { return null; }
        @Override public TerminalViewport getViewport() { return null; }
        @Override public SessionFrame getFrame() { return null; }
        @Override public byte[] drainReplies() { return new byte[0]; }
        @Override public List<TerminalClipboardCapture> takeClipboardRequests() {
            if (pendingClipboard.isEmpty()) return Collections.emptyList();
            List<TerminalClipboardCapture> copy = new ArrayList<>(pendingClipboard);
            pendingClipboard.clear();
            return copy;
        }
        @Override public boolean takeClipboardReset() {
            boolean value = clipboardResetEvent;
            clipboardResetEvent = false;
            return value;
        }
        @Override public void complete(int exitStatus) { }
        @Override public void close() { closes++; }
    }

    private static final class Prompt {
        final long id;
        final TerminalClipboardRequest request;
        final boolean cleared;

        Prompt(long id, TerminalClipboardRequest request) {
            this.id = id;
            this.request = request;
            this.cleared = request.kind == TerminalClipboardRequest.Kind.CLEAR;
        }
    }

    private static final class OpenSession {
        final List<Prompt> prompts = new ArrayList<>();
        final List<TerminalClipboardRequest> clipboardWrites = new ArrayList<>();
        final List<String> order = new ArrayList<>();
        final AtomicInteger clears = new AtomicInteger();
        final AtomicInteger finishes = new AtomicInteger();
        final List<byte[]> writes = new ArrayList<>();
        boolean canConfirm = true;
        String clipboardText;
        int clipboardReads;
        final FakeBackend backend;
        final TerminalSession session;

        OpenSession() {
            backend = new FakeBackend();
            TerminalSessionClient client = (TerminalSessionClient) Proxy.newProxyInstance(
                TerminalSessionClient.class.getClassLoader(),
                new Class<?>[]{TerminalSessionClient.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "onClipboardWriteRequested":
                            prompts.add(new Prompt((Long) args[1], (TerminalClipboardRequest) args[2]));
                            order.add("prompt");
                            break;
                        case "onClipboardWrite":
                            clipboardWrites.add((TerminalClipboardRequest) args[1]);
                            order.add("write");
                            break;
                        case "onClipboardRequestsCleared":
                            clears.incrementAndGet();
                            order.add("cleared");
                            break;
                        case "canConfirmClipboardWrites":
                            return canConfirm;
                        case "readClipboardForOsc52":
                            clipboardReads++;
                            order.add("read");
                            return clipboardText;
                        case "onSessionFinished":
                            finishes.incrementAndGet();
                            order.add("finish");
                            break;
                        default:
                            break;
                    }
                    if (method.getReturnType() == boolean.class) return false;
                    if (method.getReturnType() == int.class) return 0;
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
            session.mOutboundSink = (data, offset, count) -> {
                byte[] copy = new byte[count];
                System.arraycopy(data, offset, copy, 0, count);
                writes.add(copy);
                return ByteQueue.OfferResult.ACCEPTED;
            };
            session.mShellPid = 1234;
            backend.closes = 0;
        }

        void sync() {
            session.updateSize(80, 24, 8, 16);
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

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static String repeat(char c, int count) {
        char[] chars = new char[count];
        Arrays.fill(chars, c);
        return new String(chars);
    }

    public void testReadsDeniedByDefaultReplyEmptyInOrder() {
        OpenSession open = new OpenSession();
        open.session.write("A".getBytes(StandardCharsets.UTF_8), 0, 1);
        open.backend.enqueue("52;c;?", true);
        open.backend.enqueue("52;;?", false);
        open.sync();

        assertEquals("A\033]52;c;\007\033]52;c;\033\\", new String(open.outbound(),
            StandardCharsets.UTF_8));
        assertEquals(0, open.clipboardReads);
        assertTrue(open.prompts.isEmpty());
        assertTrue(open.clipboardWrites.isEmpty());
    }

    public void testReadsEnabledUseClientClipboardAndBoundReply() {
        OpenSession open = new OpenSession();
        open.session.setClipboardReadsEnabled(true);
        open.clipboardText = "Hello";
        open.backend.enqueue("52;c;?", false);
        open.sync();
        assertEquals("\033]52;c;SGVsbG8=\033\\", new String(open.outbound(), StandardCharsets.UTF_8));
        assertEquals(1, open.clipboardReads);

        OpenSession unavailable = new OpenSession();
        unavailable.session.setClipboardReadsEnabled(true);
        unavailable.backend.enqueue("52;c;?", true);
        unavailable.sync();
        assertEquals("\033]52;c;\007", new String(unavailable.outbound(), StandardCharsets.UTF_8));

        OpenSession oversized = new OpenSession();
        oversized.session.setClipboardReadsEnabled(true);
        oversized.clipboardText = repeat('a', TerminalClipboardRequest.MAX_READ_REPLY_TEXT_BYTES + 1);
        oversized.backend.enqueue("52;c;?", true);
        oversized.sync();
        assertEquals("\033]52;c;\007", new String(oversized.outbound(), StandardCharsets.UTF_8));

        OpenSession oversizedBytes = new OpenSession();
        oversizedBytes.session.setClipboardReadsEnabled(true);
        String multiByte = repeat('\u00e9', TerminalClipboardRequest.MAX_READ_REPLY_TEXT_BYTES / 2 + 1);
        assertTrue(multiByte.length() <= TerminalClipboardRequest.MAX_READ_REPLY_TEXT_BYTES);
        assertTrue(bytes(multiByte).length > TerminalClipboardRequest.MAX_READ_REPLY_TEXT_BYTES);
        oversizedBytes.clipboardText = multiByte;
        oversizedBytes.backend.enqueue("52;c;?", false);
        oversizedBytes.sync();
        assertEquals("\033]52;c;\033\\",
            new String(oversizedBytes.outbound(), StandardCharsets.UTF_8));

        OpenSession huge = new OpenSession();
        huge.session.setClipboardReadsEnabled(true);
        huge.clipboardText = repeat('a', TerminalClipboardRequest.MAX_READ_REPLY_TEXT_BYTES * 8);
        huge.backend.enqueue("52;c;?", true);
        huge.sync();
        assertEquals("\033]52;c;\007", new String(huge.outbound(), StandardCharsets.UTF_8));
    }

    public void testReadReplyIsAtomicUnderOutboundBackpressure() {
        OpenSession dropped = new OpenSession();
        dropped.session.setClipboardReadsEnabled(true);
        dropped.session.mOutboundSink = (data, offset, count) -> ByteQueue.OfferResult.FULL;
        int stagedLength = TerminalSession.OUTBOUND_STAGE_LIMIT;
        byte[] staged = new byte[stagedLength];
        Arrays.fill(staged, (byte) 'A');
        dropped.session.write(staged, 0, staged.length);
        assertTrue(dropped.writes.isEmpty());

        dropped.clipboardText = repeat('b', 6000);
        dropped.backend.enqueue("52;c;?", true);
        dropped.sync();
        assertTrue(dropped.writes.isEmpty());

        dropped.session.mOutboundSink = (data, offset, count) -> {
            byte[] copy = new byte[count];
            System.arraycopy(data, offset, copy, 0, count);
            dropped.writes.add(copy);
            return ByteQueue.OfferResult.ACCEPTED;
        };
        dropped.session.write(bytes("Z"), 0, 1);
        String out = new String(dropped.outbound(), StandardCharsets.UTF_8);
        assertEquals(stagedLength + 1, out.length());
        assertFalse(out.contains("\033]52"));
        assertEquals('A', out.charAt(0));
        assertEquals('Z', out.charAt(stagedLength));

        OpenSession queued = new OpenSession();
        queued.session.setClipboardReadsEnabled(true);
        queued.clipboardText = "Hello";
        queued.session.mOutboundSink = (data, offset, count) -> ByteQueue.OfferResult.FULL;
        queued.session.write(bytes("A"), 0, 1);
        queued.backend.enqueue("52;c;?", true);
        queued.sync();
        assertTrue(queued.writes.isEmpty());

        queued.session.mOutboundSink = (data, offset, count) -> {
            byte[] copy = new byte[count];
            System.arraycopy(data, offset, copy, 0, count);
            queued.writes.add(copy);
            return ByteQueue.OfferResult.ACCEPTED;
        };
        queued.session.write(bytes("B"), 0, 1);
        assertEquals("A\033]52;c;SGVsbG8=\007B",
            new String(queued.outbound(), StandardCharsets.UTF_8));
    }

    public void testReadBurstIsRateLimitedToEmptyReplies() {
        OpenSession open = new OpenSession();
        open.session.setClipboardReadsEnabled(true);
        open.clipboardText = "Hello";
        int requests = TerminalProtocolPolicy.CLIPBOARD_READ_BURST + 6;
        for (int i = 0; i < requests; i++) open.backend.enqueue("52;c;?", true);
        open.sync();

        assertEquals(TerminalProtocolPolicy.CLIPBOARD_READ_BURST, open.clipboardReads);
        StringBuilder expected = new StringBuilder();
        for (int i = 0; i < TerminalProtocolPolicy.CLIPBOARD_READ_BURST; i++)
            expected.append("\033]52;c;SGVsbG8=\007");
        for (int i = TerminalProtocolPolicy.CLIPBOARD_READ_BURST; i < requests; i++)
            expected.append("\033]52;c;\007");
        assertEquals(expected.toString(), new String(open.outbound(), StandardCharsets.UTF_8));
    }

    public void testWritesDisabledByDefaultAndRequireConfirmation() {
        OpenSession disabled = new OpenSession();
        disabled.backend.enqueue("52;c;SGVsbG8=", true);
        disabled.sync();
        assertTrue(disabled.prompts.isEmpty());
        assertTrue(disabled.clipboardWrites.isEmpty());

        OpenSession open = new OpenSession();
        open.session.setClipboardWritesEnabled(true);
        open.backend.enqueue("52;c;SGVsbG8=", true);
        open.sync();
        assertEquals(1, open.prompts.size());
        Prompt prompt = open.prompts.get(0);
        assertFalse(prompt.cleared);
        assertEquals(TerminalClipboardRequest.Kind.WRITE, prompt.request.kind);
        assertEquals("c", prompt.request.selection);
        assertEquals("Hello", prompt.request.text);
        assertTrue(prompt.id > 0);
        assertTrue(open.clipboardWrites.isEmpty());

        assertTrue(open.session.confirmClipboardWrite(prompt.id));
        assertEquals(1, open.clipboardWrites.size());
        assertSame(prompt.request, open.clipboardWrites.get(0));
        assertFalse(open.session.confirmClipboardWrite(prompt.id));
        assertFalse(open.session.cancelClipboardWrite(prompt.id));

        open.session.setClipboardWritesEnabled(false);
        open.session.setClipboardWritesEnabled(true);
        open.backend.enqueue("52;c;", true);
        open.sync();
        assertEquals(2, open.prompts.size());
        Prompt clear = open.prompts.get(1);
        assertTrue(clear.cleared);
        assertEquals(TerminalClipboardRequest.Kind.CLEAR, clear.request.kind);
        assertNull(clear.request.text);
        assertTrue(open.session.confirmClipboardWrite(clear.id));
        assertEquals(2, open.clipboardWrites.size());
        assertEquals(TerminalClipboardRequest.Kind.CLEAR, open.clipboardWrites.get(1).kind);
    }

    public void testOffMainThreadConfirmationIsRejected() throws Exception {
        OpenSession open = new OpenSession();
        open.session.setClipboardWritesEnabled(true);
        open.backend.enqueue("52;c;SGVsbG8=", true);
        open.sync();
        long id = open.prompts.get(0).id;
        java.util.concurrent.atomic.AtomicBoolean result =
            new java.util.concurrent.atomic.AtomicBoolean(true);
        Thread worker = new Thread(() -> result.set(open.session.confirmClipboardWrite(id)));
        worker.start();
        worker.join();
        assertFalse(result.get());
        assertTrue(open.clipboardWrites.isEmpty());
        assertFalse(open.session.confirmClipboardWrite(id));
    }

    public void testCancelDisableAndCapacityCancelPendingWrites() {
        OpenSession cancel = new OpenSession();
        cancel.session.setClipboardWritesEnabled(true);
        cancel.backend.enqueue("52;c;SGVsbG8=", true);
        cancel.sync();
        long id = cancel.prompts.get(0).id;
        assertTrue(cancel.session.cancelClipboardWrite(id));
        assertFalse(cancel.session.cancelClipboardWrite(id));
        assertFalse(cancel.session.confirmClipboardWrite(id));
        assertTrue(cancel.clipboardWrites.isEmpty());

        OpenSession disable = new OpenSession();
        disable.session.setClipboardWritesEnabled(true);
        disable.backend.enqueue("52;c;SGVsbG8=", true);
        disable.sync();
        long pending = disable.prompts.get(0).id;
        disable.session.setClipboardWritesEnabled(false);
        assertEquals(1, disable.clears.get());
        assertFalse(disable.session.confirmClipboardWrite(pending));
        assertTrue(disable.clipboardWrites.isEmpty());

        OpenSession capacity = new OpenSession();
        capacity.session.setClipboardWritesEnabled(true);
        for (int i = 0; i < TerminalProtocolPolicy.MAX_PENDING_CLIPBOARD_REQUESTS + 1; i++)
            capacity.backend.enqueue("52;c;SGVsbG8=", true);
        capacity.sync();
        assertEquals(TerminalProtocolPolicy.MAX_PENDING_CLIPBOARD_REQUESTS, capacity.prompts.size());
        assertEquals(0, capacity.clipboardWrites.size());
    }

    public void testClientWithoutConfirmationCancelsPending() {
        OpenSession open = new OpenSession();
        open.canConfirm = false;
        open.session.setClipboardWritesEnabled(true);
        open.backend.enqueue("52;c;SGVsbG8=", true);
        open.sync();
        assertTrue(open.prompts.isEmpty());
        assertTrue(open.clipboardWrites.isEmpty());
        open.session.setClipboardWritesEnabled(false);
        assertEquals(0, open.clears.get());
    }

    public void testMalformedAndSelectionCapturesIgnored() {
        OpenSession open = new OpenSession();
        open.session.setClipboardReadsEnabled(true);
        open.session.setClipboardWritesEnabled(true);
        open.backend.enqueue("52;p;SGVsbG8=", true);
        open.backend.enqueue("52;c;??", true);
        open.backend.enqueue("52;c", true);
        open.backend.enqueue("53;c;SGVsbG8=", true);
        open.sync();
        assertTrue(open.prompts.isEmpty());
        assertTrue(open.clipboardWrites.isEmpty());
        assertTrue(open.writes.isEmpty());
        assertEquals(0, open.clipboardReads);
    }

    public void testResetExitAndCloseCancelPendingAndReplies() throws Exception {
        OpenSession reset = new OpenSession();
        reset.session.setClipboardWritesEnabled(true);
        reset.backend.enqueue("52;c;SGVsbG8=", true);
        reset.sync();
        long id = reset.prompts.get(0).id;
        reset.session.reset();
        assertEquals(1, reset.clears.get());
        assertFalse(reset.session.confirmClipboardWrite(id));
        assertTrue(reset.clipboardWrites.isEmpty());

        OpenSession ris = new OpenSession();
        ris.session.setClipboardWritesEnabled(true);
        ris.backend.enqueue("52;c;SGVsbG8=", true);
        ris.sync();
        long risId = ris.prompts.get(0).id;
        ris.backend.clipboardResetEvent = true;
        ris.sync();
        assertEquals(1, ris.clears.get());
        assertFalse(ris.session.confirmClipboardWrite(risId));
        assertTrue(ris.clipboardWrites.isEmpty());

        OpenSession exit = new OpenSession();
        exit.session.setClipboardWritesEnabled(true);
        exit.backend.enqueue("52;c;SGVsbG8=", true);
        exit.sync();
        long exitId = exit.prompts.get(0).id;
        Method handleExit = TerminalSession.class.getDeclaredMethod("handleExperimentalExit", int.class);
        handleExit.setAccessible(true);
        handleExit.invoke(exit.session, 0);
        assertEquals(1, exit.clears.get());
        assertFalse(exit.session.confirmClipboardWrite(exitId));
        assertTrue(exit.clipboardWrites.isEmpty());
        assertEquals(1, exit.backend.closes);
        assertEquals(1, exit.finishes.get());
        assertEquals("cleared", exit.order.get(exit.order.size() - 2));
        assertEquals("finish", exit.order.get(exit.order.size() - 1));

        OpenSession closed = new OpenSession();
        closed.session.setClipboardWritesEnabled(true);
        closed.backend.enqueue("52;c;SGVsbG8=", true);
        closed.sync();
        long closedId = closed.prompts.get(0).id;
        closed.session.mBackendClosed = true;
        assertFalse(closed.session.confirmClipboardWrite(closedId));
        assertTrue(closed.clipboardWrites.isEmpty());
    }

    public void testJavaBackendClipboardNoOp() {
        JavaSessionBackend backend = new JavaSessionBackend(new NullOutput(), 10, 4, 8, 16, 10, null);
        try {
            byte[] bytes = "\033]52;c;SGVsbG8=\007".getBytes(StandardCharsets.UTF_8);
            backend.feed(bytes, bytes.length);
            assertTrue(backend.takeClipboardRequests().isEmpty());
            assertFalse(backend.takeClipboardReset());
            backend.reset();
            assertTrue(backend.takeClipboardRequests().isEmpty());
            assertFalse(backend.takeClipboardReset());
            backend.complete(0);
        } finally {
            backend.close();
        }
        assertTrue(backend.takeClipboardRequests().isEmpty());
    }

}
