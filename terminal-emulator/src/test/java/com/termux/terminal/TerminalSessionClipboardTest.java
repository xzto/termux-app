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
        boolean pasteSupported;
        String pastedText;
        int pasteCalls;
        boolean imagePasteSupported;
        byte[] pastedImage;
        int imagePasteCalls;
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
        @Override public boolean pasteText(String text) {
            pasteCalls++;
            pastedText = text;
            return pasteSupported;
        }
        @Override public boolean pasteImage(byte[] imagePng) {
            imagePasteCalls++;
            pastedImage = imagePng;
            return imagePasteSupported;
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
        boolean writeSucceeds = true;
        RuntimeException writeFailure;
        String clipboardText;
        byte[] clipboardImage;
        int clipboardReads;
        int clipboardImageReads;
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
                            if (writeFailure != null) throw writeFailure;
                            return writeSucceeds;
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
                        case "readClipboardImageForKitty":
                            clipboardImageReads++;
                            order.add("imageRead");
                            return clipboardImage;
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


    public void testKittyReadUsesExistingPolicyAndStrictMimes() {
        OpenSession denied = new OpenSession();
        denied.clipboardText = "Hello";
        denied.clipboardImage = new byte[]{(byte) 0x89, 'P', 'N', 'G'};
        TerminalKittyClipboard.ReadResult result = denied.session.readClipboardForKitty(
            0, new String[]{"text/plain"}, false, "app", false, false);
        assertEquals(TerminalKittyClipboard.RESULT_DENIED, result.status);
        assertEquals(0, denied.clipboardReads);
        assertEquals(0, denied.clipboardImageReads);

        OpenSession open = new OpenSession();
        open.session.setClipboardReadsEnabled(true);
        open.clipboardText = "Hello";
        open.clipboardImage = new byte[]{(byte) 0x89, 'P', 'N', 'G'};
        result = open.session.readClipboardForKitty(0, new String[]{"text/plain"}, false, "app", false, false);
        assertEquals(TerminalKittyClipboard.RESULT_SUCCESS, result.status);
        assertEquals("Hello", result.text);
        assertTrue(result.available);
        assertFalse(result.imageAvailable);
        assertEquals(1, open.clipboardReads);
        assertEquals(0, open.clipboardImageReads);

        result = open.session.readClipboardForKitty(0, new String[]{"image/png"}, false, "app", false, false);
        assertEquals(TerminalKittyClipboard.RESULT_SUCCESS, result.status);
        assertNull(result.text);
        assertNotNull(result.imagePng);
        assertEquals((byte) 0x89, result.imagePng[0]);
        assertFalse(result.available);
        assertTrue(result.imageAvailable);
        assertEquals(1, open.clipboardReads);
        assertEquals(1, open.clipboardImageReads);

        result = open.session.readClipboardForKitty(0, new String[]{"image/jpeg"}, false, "app", false, false);
        assertEquals(TerminalKittyClipboard.RESULT_UNSUPPORTED, result.status);
        assertEquals(1, open.clipboardReads);
        assertEquals(1, open.clipboardImageReads);

        OpenSession listing = new OpenSession();
        listing.session.setClipboardReadsEnabled(true);
        listing.clipboardText = "Hello";
        listing.clipboardImage = new byte[]{(byte) 0x89, 'P', 'N', 'G'};
        result = listing.session.readClipboardForKitty(0, new String[0], true, "app", false, false);
        assertEquals(TerminalKittyClipboard.RESULT_SUCCESS, result.status);
        assertTrue(result.available);
        assertTrue(result.imageAvailable);
        assertNull(result.text);
        assertNull(result.imagePng);

        OpenSession granted = new OpenSession();
        granted.clipboardText = "Pasted";
        granted.clipboardImage = new byte[]{(byte) 0x89, 'P', 'N', 'G'};
        result = granted.session.readClipboardForKitty(0, new String[]{"text/plain", "image/png"}, false, "app", true, false);
        assertEquals(TerminalKittyClipboard.RESULT_SUCCESS, result.status);
        assertEquals("Pasted", result.text);
        assertNotNull(result.imagePng);
        assertTrue(result.available && result.imageAvailable);
        assertEquals(1, granted.clipboardReads);
        assertEquals(1, granted.clipboardImageReads);

        OpenSession rateLimited = new OpenSession();
        rateLimited.session.setClipboardReadsEnabled(true);
        rateLimited.clipboardText = "Hello";
        int requests = TerminalProtocolPolicy.CLIPBOARD_READ_BURST + 1;
        TerminalKittyClipboard.ReadResult last = null;
        for (int i = 0; i < requests; i++) {
            last = rateLimited.session.readClipboardForKitty(
                0, new String[]{"text/plain"}, false, "app", false, false);
        }
        assertEquals(TerminalKittyClipboard.RESULT_BUSY, last.status);
        assertEquals(TerminalProtocolPolicy.CLIPBOARD_READ_BURST, rateLimited.clipboardReads);

        OpenSession selection = new OpenSession();
        selection.session.setClipboardReadsEnabled(true);
        selection.session.setClipboardAllowedSelections("c");
        selection.clipboardText = "Hello";
        selection.clipboardImage = new byte[]{(byte) 0x89, 'P', 'N', 'G'};
        result = selection.session.readClipboardForKitty(1, new String[]{"text/plain"}, false, "app", false, false);
        assertEquals(TerminalKittyClipboard.RESULT_DENIED, result.status);
        result = selection.session.readClipboardForKitty(1, new String[]{"image/png"}, false, "app", false, false);
        assertEquals(TerminalKittyClipboard.RESULT_DENIED, result.status);
    }

    public void testKittyImageReadIsBoundedAndIndependent() {
        OpenSession open = new OpenSession();
        open.session.setClipboardReadsEnabled(true);
        open.clipboardText = "Hello";
        byte[] image = new byte[]{(byte) 0x89, 'P', 'N', 'G'};
        open.clipboardImage = image;

        TerminalKittyClipboard.ReadResult result = open.session.readClipboardForKitty(
            0, new String[]{"image/png", "text/plain"}, false, "app", false, false);
        assertEquals(TerminalKittyClipboard.RESULT_SUCCESS, result.status);
        assertEquals("Hello", result.text);
        assertSame(image, result.imagePng);
        assertTrue(result.available && result.imageAvailable);

        // Oversized image data is rejected without rejecting the text request.
        OpenSession oversized = new OpenSession();
        oversized.session.setClipboardReadsEnabled(true);
        oversized.clipboardImage = new byte[TerminalPaste.MAX_IMAGE_BYTES + 1];
        result = oversized.session.readClipboardForKitty(
            0, new String[]{"image/png"}, false, "app", false, false);
        assertEquals(TerminalKittyClipboard.RESULT_SUCCESS, result.status);
        assertNull(result.imagePng);
        assertFalse(result.imageAvailable);

        OpenSession empty = new OpenSession();
        empty.session.setClipboardReadsEnabled(true);
        empty.clipboardImage = new byte[0];
        result = empty.session.readClipboardForKitty(
            0, new String[]{"image/png"}, false, "app", false, false);
        assertEquals(TerminalKittyClipboard.RESULT_SUCCESS, result.status);
        assertNull(result.imagePng);
        assertFalse(result.imageAvailable);
    }

    public void testKittyWriteConfirmationAndMimeValidation() {
        OpenSession disabled = new OpenSession();
        TerminalKittyClipboard.WriteResult result = disabled.session.writeClipboardForKitty(
            0, new String[]{"text/plain"}, new byte[][]{bytes("Hello")}, "app", false, true);
        assertEquals(TerminalKittyClipboard.RESULT_DENIED, result.status);
        assertTrue(disabled.prompts.isEmpty());

        OpenSession open = new OpenSession();
        open.session.setClipboardWritesEnabled(true);
        result = open.session.writeClipboardForKitty(
            0, new String[]{"text/plain", "TEXT", "UTF8_STRING"},
            new byte[][]{bytes("Hello"), bytes("Hello"), bytes("Hello")}, "app", false, true);
        assertEquals(TerminalKittyClipboard.RESULT_BUSY, result.status);
        assertEquals(1, open.prompts.size());
        assertEquals(TerminalClipboardRequest.Kind.WRITE, open.prompts.get(0).request.kind);
        assertEquals("Hello", open.prompts.get(0).request.text);
        assertTrue(open.clipboardWrites.isEmpty());
        assertTrue(open.session.confirmClipboardWrite(open.prompts.get(0).id));
        assertEquals(1, open.clipboardWrites.size());
        assertEquals("Hello", open.clipboardWrites.get(0).text);

        result = open.session.writeClipboardForKitty(
            0, new String[0], new byte[0][], "app", false, false);
        assertEquals(TerminalKittyClipboard.RESULT_BUSY, result.status);
        assertEquals(TerminalClipboardRequest.Kind.CLEAR, open.prompts.get(1).request.kind);

        int prompts = open.prompts.size();
        result = open.session.writeClipboardForKitty(
            0, new String[]{"image/png"}, new byte[][]{bytes("PNG")}, "app", false, false);
        assertEquals(TerminalKittyClipboard.RESULT_UNSUPPORTED, result.status);
        assertEquals(prompts, open.prompts.size());

        result = open.session.writeClipboardForKitty(
            0, new String[]{"text/plain"}, new byte[][]{{(byte) 0xff}}, "app", false, false);
        assertEquals(TerminalKittyClipboard.RESULT_INVALID_DATA, result.status);

        result = open.session.writeClipboardForKitty(
            0, new String[]{"text/plain", "text/html"},
            new byte[][]{bytes("a"), bytes("b")}, "app", false, false);
        assertEquals(TerminalKittyClipboard.RESULT_UNSUPPORTED, result.status);

        OpenSession granted = new OpenSession();
        granted.session.setClipboardWritesEnabled(true);
        result = granted.session.writeClipboardForKitty(
            0, new String[]{"text/plain"}, new byte[][]{bytes("Direct")}, "app", true, true);
        assertEquals(TerminalKittyClipboard.RESULT_SUCCESS, result.status);
        assertFalse(result.remember);
        assertTrue(granted.prompts.isEmpty());
        assertEquals(1, granted.clipboardWrites.size());
        assertEquals("Direct", granted.clipboardWrites.get(0).text);
    }

    public void testKittyGrantedWriteRequiresSuccessAndMainThread() throws Exception {
        OpenSession failed = new OpenSession();
        failed.session.setClipboardWritesEnabled(true);
        failed.writeSucceeds = false;
        TerminalKittyClipboard.WriteResult result = failed.session.writeClipboardForKitty(
            0, new String[]{"text/plain"}, new byte[][]{bytes("Direct")}, "app", true, true);
        assertEquals(TerminalKittyClipboard.RESULT_DENIED, result.status);
        assertFalse(result.remember);
        assertEquals(1, failed.clipboardWrites.size());

        OpenSession throwing = new OpenSession();
        throwing.session.setClipboardWritesEnabled(true);
        throwing.writeFailure = new IllegalStateException("clipboard failure");
        result = throwing.session.writeClipboardForKitty(
            0, new String[]{"text/plain"}, new byte[][]{bytes("Direct")}, "app", true, true);
        assertEquals(TerminalKittyClipboard.RESULT_IO_ERROR, result.status);
        assertFalse(result.remember);

        OpenSession worker = new OpenSession();
        worker.session.setClipboardWritesEnabled(true);
        java.util.concurrent.atomic.AtomicReference<TerminalKittyClipboard.WriteResult> workerResult =
            new java.util.concurrent.atomic.AtomicReference<>();
        Thread thread = new Thread(() -> workerResult.set(worker.session.writeClipboardForKitty(
            0, new String[]{"text/plain"}, new byte[][]{bytes("Direct")}, "app", true, true)));
        thread.start();
        thread.join();
        assertEquals(TerminalKittyClipboard.RESULT_DENIED, workerResult.get().status);
        assertFalse(workerResult.get().remember);
        assertTrue(worker.clipboardWrites.isEmpty());
    }

    public void testKittyDeferredWriteCoalescesRetries() {
        OpenSession open = new OpenSession();
        open.session.setClipboardWritesEnabled(true);
        TerminalKittyClipboard.WriteResult first = open.session.writeClipboardForKitty(
            0, new String[]{"text/plain"}, new byte[][]{bytes("first")}, "app", false, false);
        assertEquals(TerminalKittyClipboard.RESULT_BUSY, first.status);
        long firstId = open.prompts.get(0).id;
        TerminalKittyClipboard.WriteResult second = open.session.writeClipboardForKitty(
            0, new String[]{"text/plain"}, new byte[][]{bytes("second")}, "app", false, false);
        assertEquals(TerminalKittyClipboard.RESULT_BUSY, second.status);
        assertEquals(1, open.clears.get());
        assertEquals(2, open.prompts.size());
        long secondId = open.prompts.get(1).id;
        assertTrue(secondId > firstId);
        assertFalse(open.session.confirmClipboardWrite(firstId));
        assertTrue(open.clipboardWrites.isEmpty());
        assertTrue(open.session.confirmClipboardWrite(secondId));
        assertEquals(1, open.clipboardWrites.size());
        assertEquals("second", open.clipboardWrites.get(0).text);
    }

    public void testAlwaysAllowBypassesPromptsAndRespectsEnableToggle() {
        OpenSession open = new OpenSession();
        open.session.setClipboardWritesEnabled(true);
        open.session.setClipboardWritesAlwaysAllowed(true);
        TerminalKittyClipboard.WriteResult result = open.session.writeClipboardForKitty(
            0, new String[]{"text/plain"}, new byte[][]{bytes("Direct")}, "app", false, false);
        assertEquals(TerminalKittyClipboard.RESULT_SUCCESS, result.status);
        assertTrue(open.prompts.isEmpty());
        assertEquals(1, open.clipboardWrites.size());

        result = open.session.writeClipboardForKitty(
            0, new String[0], new byte[0][], "app", false, false);
        assertEquals(TerminalKittyClipboard.RESULT_SUCCESS, result.status);
        assertTrue(open.prompts.isEmpty());
        assertEquals(2, open.clipboardWrites.size());

        open.session.setClipboardWritesEnabled(false);
        result = open.session.writeClipboardForKitty(
            0, new String[]{"text/plain"}, new byte[][]{bytes("Denied")}, "app", false, false);
        assertEquals(TerminalKittyClipboard.RESULT_DENIED, result.status);
        open.session.setClipboardWritesEnabled(true);
        open.session.setClipboardWritesAlwaysAllowed(false);
        result = open.session.writeClipboardForKitty(
            0, new String[]{"text/plain"}, new byte[][]{bytes("Prompt")}, "app", false, false);
        assertEquals(TerminalKittyClipboard.RESULT_BUSY, result.status);
        assertEquals(1, open.prompts.size());
        assertEquals(2, open.clipboardWrites.size());
    }

    public void testAlwaysAllowWritesOsc52WithoutPrompt() {
        OpenSession open = new OpenSession();
        open.session.setClipboardWritesEnabled(true);
        open.session.setClipboardWritesAlwaysAllowed(true);
        open.backend.enqueue("52;c;SGVsbG8=", true);
        open.sync();
        assertTrue(open.prompts.isEmpty());
        assertEquals(1, open.clipboardWrites.size());
        assertEquals("Hello", open.clipboardWrites.get(0).text);
    }

    public void testNativePasteDelegatesToBackend() {
        OpenSession open = new OpenSession();
        open.backend.pasteSupported = false;
        assertFalse(open.session.pasteText("line\ncontrol\033"));
        assertEquals(1, open.backend.pasteCalls);
        open.backend.pasteSupported = true;
        assertTrue(open.session.pasteText("line\ncontrol\033"));
        assertEquals("line\ncontrol\033", open.backend.pastedText);
        assertFalse(open.session.pasteText(null));

        open.backend.pasteCalls = 0;
        assertFalse(open.session.pasteText(repeat('a', TerminalPaste.MAX_TEXT_BYTES + 1)));
        assertEquals(0, open.backend.pasteCalls);
    }

    public void testNativeImagePasteDelegatesToBackendBounded() {
        OpenSession open = new OpenSession();
        byte[] image = new byte[]{(byte) 0x89, 'P', 'N', 'G'};
        open.backend.imagePasteSupported = false;
        assertFalse(open.session.pasteImage(image));
        assertEquals(1, open.backend.imagePasteCalls);
        assertSame(image, open.backend.pastedImage);
        open.backend.imagePasteSupported = true;
        assertTrue(open.session.pasteImage(image));
        assertEquals(2, open.backend.imagePasteCalls);

        open.backend.imagePasteCalls = 0;
        assertFalse(open.session.pasteImage(null));
        assertFalse(open.session.pasteImage(new byte[0]));
        assertFalse(open.session.pasteImage(new byte[TerminalPaste.MAX_IMAGE_BYTES + 1]));
        assertEquals(0, open.backend.imagePasteCalls);
        open.session.mBackendClosed = true;
        assertFalse(open.session.pasteImage(image));
        assertEquals(0, open.backend.imagePasteCalls);
    }

}
