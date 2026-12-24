package com.termux.terminal;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import junit.framework.TestCase;

public class TerminalSessionKeyRoutingTest extends TestCase {

    private static final TerminalKeyEvent PRESS_A = new TerminalKeyEvent(
        TerminalKeyEvent.Key.A, TerminalKeyEvent.Action.PRESS,
        TerminalKeyEvent.MOD_CTRL, TerminalKeyEvent.MOD_SHIFT,
        new byte[]{'a'}, 'a', false);

    private static final class NullOutput extends TerminalOutput {
        @Override public void write(byte[] data, int offset, int count) { }
        @Override public void titleChanged(String oldTitle, String newTitle) { }
        @Override public void onCopyTextToClipboard(String text) { }
        @Override public void onPasteTextFromClipboard() { }
        @Override public void onBell() { }
        @Override public void onColorsChanged() { }
    }

    private static final class FakeBackend implements SessionBackend {
        interface Encoder {
            byte[] encode(TerminalKeyEvent event);
        }

        final List<TerminalKeyEvent> events = new ArrayList<>();
        Encoder encoder = event -> new byte[0];
        int drains;
        int titles;
        int frames;
        int feeds;
        boolean supportsKeys = true;

        @Override public void feed(byte[] bytes, int length) { feeds++; }
        @Override public void resize(int columns, int rows, int cellWidth, int cellHeight) { }
        @Override public void reset() { }
        @Override public void updateTerminalSessionClient(TerminalSessionClient client) { }
        @Override public String getTitle() { titles++; return null; }
        @Override public TerminalEmulator getEmulator() { return null; }
        @Override public TerminalViewport getViewport() { return null; }
        @Override public SessionFrame getFrame() { frames++; return null; }
        @Override public byte[] drainReplies() { drains++; return new byte[0]; }
        @Override public void complete(int exitStatus) { }
        @Override public void close() { }
        @Override public boolean supportsKeyEncoding() { return supportsKeys; }
        @Override public byte[] encodeKey(TerminalKeyEvent event) {
            events.add(event);
            return encoder.encode(event);
        }
    }

    private static final class OpenSession {
        final TerminalSession session;
        final FakeBackend backend;
        final List<byte[]> writes = new ArrayList<>();

        OpenSession(FakeBackend backend) {
            this.backend = backend;
            session = new TerminalSession("/system/bin/sh", "/",
                new String[]{"/system/bin/sh"}, new String[0], 10, null,
                (o, c, r, w, h, t, cl) -> backend);
            boolean spawnFailed = false;
            try {
                session.updateSize(80, 24, 8, 16);
            } catch (RuntimeException | Error expected) {
                // Expected before the fake backend can be used without a PTY.
                spawnFailed = true;
            }
            assertTrue("Native spawn must fail in JVM unit tests", spawnFailed);
            session.mBackendClosed = false;
            session.mOutboundSink = (data, offset, count) -> {
                byte[] copy = new byte[count];
                System.arraycopy(data, offset, copy, 0, count);
                writes.add(copy);
                return ByteQueue.OfferResult.ACCEPTED;
            };
            session.mShellPid = 1234;
            backend.drains = 0;
            backend.titles = 0;
            backend.frames = 0;
            backend.feeds = 0;
        }
    }

    private static byte[] bytes(int... values) {
        byte[] result = new byte[values.length];
        for (int i = 0; i < values.length; i++) result[i] = (byte) values[i];
        return result;
    }

    public void testJavaBackendCapabilityFalseAndNoEncoder() {
        SessionBackend backend = new JavaSessionBackend(new NullOutput(), 10, 4, 8, 16, 10, null);
        try {
            assertFalse(backend.supportsKeyEncoding());
            assertNull(backend.encodeKey(PRESS_A));
        } finally {
            backend.close();
        }

        TerminalSession session = new TerminalSession("/system/bin/sh", "/",
            new String[]{"/system/bin/sh"}, new String[0], 10, null);
        assertFalse(session.supportsKeyEncoding());
        assertFalse(session.sendKey(PRESS_A));
        assertFalse(session.sendKeyTap(PRESS_A));
    }

    public void testSendKeyRoutesOnceWithoutRepliesOrFrames() {
        OpenSession open = new OpenSession(new FakeBackend());
        byte[] encoded = bytes(1, 2, 3);
        open.backend.encoder = event -> encoded;

        assertTrue(open.session.sendKey(PRESS_A));
        assertEquals(1, open.backend.events.size());
        assertSame(PRESS_A, open.backend.events.get(0));
        assertEquals(1, open.writes.size());
        assertTrue(java.util.Arrays.equals(encoded, open.writes.get(0)));
        assertEquals(0, open.backend.drains);
        assertEquals(0, open.backend.titles);
        assertEquals(0, open.backend.frames);
        assertEquals(0, open.backend.feeds);
        assertTrue(open.session.supportsKeyEncoding());
    }

    public void testSendKeyNoOutputIsConsumedWithoutWrite() {
        OpenSession open = new OpenSession(new FakeBackend());
        open.backend.encoder = event -> new byte[0];

        assertTrue(open.session.sendKey(PRESS_A));
        assertEquals(1, open.backend.events.size());
        assertTrue(open.writes.isEmpty());
    }

    public void testReleaseNoOutputIsConsumedWithoutWrite() {
        OpenSession open = new OpenSession(new FakeBackend());
        TerminalKeyEvent release = new TerminalKeyEvent(PRESS_A.key, TerminalKeyEvent.Action.RELEASE,
            PRESS_A.mods, PRESS_A.consumedMods, new byte[0], PRESS_A.unshiftedCodepoint, false);
        open.backend.encoder = event -> new byte[0];

        assertTrue(open.session.sendKey(release));
        assertEquals(1, open.backend.events.size());
        assertTrue(open.writes.isEmpty());
    }

    public void testSendKeyFailureDropsWithoutFallback() {
        OpenSession open = new OpenSession(new FakeBackend());
        open.backend.encoder = event -> null;

        assertFalse(open.session.sendKey(PRESS_A));
        assertEquals(1, open.backend.events.size());
        assertTrue(open.writes.isEmpty());
    }

    public void testClosedSessionDropsBeforeEncoding() {
        OpenSession open = new OpenSession(new FakeBackend());
        open.backend.encoder = event -> bytes(9);

        open.session.mBackendClosed = true;
        assertFalse(open.session.sendKey(PRESS_A));
        assertFalse(open.session.sendKeyTap(PRESS_A));

        open.session.mBackendClosed = false;
        open.session.mShellPid = -1;
        assertFalse(open.session.sendKey(PRESS_A));
        assertFalse(open.session.sendKeyTap(PRESS_A));
        assertTrue(open.backend.events.isEmpty());
        assertTrue(open.writes.isEmpty());
    }

    public void testSendKeyTapQueuesPressAndReleaseInOneSlice() {
        OpenSession open = new OpenSession(new FakeBackend());
        open.backend.encoder = event -> event.action == TerminalKeyEvent.Action.PRESS
            ? bytes(1, 2) : bytes(3);

        assertTrue(open.session.sendKeyTap(PRESS_A));
        assertEquals(2, open.backend.events.size());
        TerminalKeyEvent press = open.backend.events.get(0);
        TerminalKeyEvent release = open.backend.events.get(1);
        assertEquals(TerminalKeyEvent.Action.PRESS, press.action);
        assertEquals(TerminalKeyEvent.Action.RELEASE, release.action);
        assertEquals(press.key, release.key);
        assertEquals(press.mods, release.mods);
        assertEquals(press.consumedMods, release.consumedMods);
        assertEquals(press.unshiftedCodepoint, release.unshiftedCodepoint);
        assertEquals(press.composing, release.composing);
        assertEquals(0, release.getUtf8().length);
        assertEquals(1, open.writes.size());
        assertTrue(java.util.Arrays.equals(bytes(1, 2, 3), open.writes.get(0)));
        assertEquals(0, open.backend.drains);
        assertEquals(0, open.backend.frames);
    }

    public void testSendKeyTapFailureDropsWholeTap() {
        OpenSession open = new OpenSession(new FakeBackend());
        open.backend.encoder = event -> event.action == TerminalKeyEvent.Action.PRESS
            ? bytes(1) : null;

        assertFalse(open.session.sendKeyTap(PRESS_A));
        assertEquals(2, open.backend.events.size());
        assertTrue(open.writes.isEmpty());
    }

    public void testSendKeyTapQueueFailureOffersOneCompleteSlice() {
        OpenSession open = new OpenSession(new FakeBackend());
        open.backend.encoder = event -> event.action == TerminalKeyEvent.Action.PRESS
            ? bytes(1, 2) : bytes(3);
        List<Integer> offered = new ArrayList<>();
        open.session.mOutboundSink = (data, offset, count) -> {
            offered.add(count);
            return ByteQueue.OfferResult.FULL;
        };

        open.session.sendKeyTap(PRESS_A);
        assertEquals(1, offered.size());
        assertEquals(Integer.valueOf(3), offered.get(0));
        assertTrue(open.writes.isEmpty());
    }

    public void testSendKeyTapNoOutputDoesNotWrite() {
        OpenSession open = new OpenSession(new FakeBackend());
        open.backend.encoder = event -> new byte[0];

        assertTrue(open.session.sendKeyTap(PRESS_A));
        assertEquals(2, open.backend.events.size());
        assertTrue(open.writes.isEmpty());
    }

    public void testSendKeyTapRejectsNullAndNonPress() {
        OpenSession open = new OpenSession(new FakeBackend());
        try {
            open.session.sendKeyTap(null);
            fail("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // expected
        }
        TerminalKeyEvent release = new TerminalKeyEvent(PRESS_A.key, TerminalKeyEvent.Action.RELEASE,
            PRESS_A.mods, PRESS_A.consumedMods, "a".getBytes(StandardCharsets.UTF_8),
            PRESS_A.unshiftedCodepoint, false);
        try {
            open.session.sendKeyTap(release);
            fail("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // expected
        }
        assertTrue(open.backend.events.isEmpty());
    }
}
