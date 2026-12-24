package com.termux.terminal;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import junit.framework.TestCase;

public class TerminalSessionFocusColorTest extends TestCase {

    private static final byte[] FOCUS_IN = "\033[I".getBytes(StandardCharsets.UTF_8);
    private static final byte[] FOCUS_OUT = "\033[O".getBytes(StandardCharsets.UTF_8);
    private static final byte[] DARK_REPORT = "\033[?997;1n".getBytes(StandardCharsets.UTF_8);
    private static final byte[] LIGHT_REPORT = "\033[?997;2n".getBytes(StandardCharsets.UTF_8);

    private static final class NullOutput extends TerminalOutput {
        @Override public void write(byte[] data, int offset, int count) { }
        @Override public void titleChanged(String oldTitle, String newTitle) { }
        @Override public void onCopyTextToClipboard(String text) { }
        @Override public void onPasteTextFromClipboard() { }
        @Override public void onBell() { }
        @Override public void onColorsChanged() { }
    }

    private static final class FakeBackend implements SessionBackend {
        final List<Boolean> focusRequests = new ArrayList<>();
        final List<Boolean> colorSchemeUpdates = new ArrayList<>();
        int setColorsCalls;
        int[] lastColors;
        int resets;
        int closes;
        int drains;
        int colorSchemeReports;
        boolean focusEnabled;
        boolean colorSchemeEnabled;
        boolean colorSchemeValid;
        boolean dark;
        byte[] pendingReplies = new byte[0];

        @Override public void feed(byte[] bytes, int length) { }

        @Override public void resize(int columns, int rows, int cellWidth, int cellHeight) { }

        @Override public void reset() {
            resets++;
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
            colorSchemeReports++;
            return dark ? DARK_REPORT.clone() : LIGHT_REPORT.clone();
        }

        @Override public byte[] encodeFocus(boolean gained) {
            focusRequests.add(gained);
            if (!focusEnabled) return null;
            return gained ? FOCUS_IN.clone() : FOCUS_OUT.clone();
        }

        @Override public String getTitle() { return null; }
        @Override public TerminalEmulator getEmulator() { return null; }
        @Override public TerminalViewport getViewport() { return null; }
        @Override public SessionFrame getFrame() { return null; }

        @Override public byte[] drainReplies() { return drainReplies(65536); }

        @Override public byte[] drainReplies(int maxBytes) {
            drains++;
            if (maxBytes == 0 || pendingReplies.length == 0) return new byte[0];
            int length = Math.min(maxBytes, pendingReplies.length);
            byte[] result = Arrays.copyOf(pendingReplies, length);
            pendingReplies = Arrays.copyOfRange(pendingReplies, length, pendingReplies.length);
            return result;
        }

        @Override public void complete(int exitStatus) { }
        @Override public void close() { closes++; }
    }

    private static final class OpenSession {
        final TerminalSession session;
        final FakeBackend backend;
        final List<byte[]> writes = new ArrayList<>();
        int initialSetColorsCalls;
        int[] initialColors;

        OpenSession() {
            this(new FakeBackend());
        }

        OpenSession(FakeBackend backend) {
            this.backend = backend;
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
                (output, columns, rows, cellWidth, cellHeight, transcriptRows, sessionClient) -> backend);
            boolean spawnFailed = false;
            try {
                session.updateSize(80, 24, 8, 16);
            } catch (RuntimeException | Error expected) {
                spawnFailed = true;
            }
            assertTrue("Native spawn must fail in JVM unit tests", spawnFailed);
            initialSetColorsCalls = backend.setColorsCalls;
            initialColors = backend.lastColors;
            session.mBackendClosed = false;
            session.mOutboundSink = (data, offset, count) -> {
                byte[] copy = new byte[count];
                System.arraycopy(data, offset, copy, 0, count);
                writes.add(copy);
                return ByteQueue.OfferResult.ACCEPTED;
            };
            session.mShellPid = 1234;
            backend.closes = 0;
            backend.drains = 0;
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

    private static int[] palette(int seed) {
        int[] colors = new int[TextStyle.NUM_INDEXED_COLORS];
        for (int i = 0; i < colors.length; i++) colors[i] = 0xff000000 | ((seed + i) & 0xffffff);
        return colors;
    }

    public void testFocusEnabledDisabledAndBalanced() {
        OpenSession open = new OpenSession();

        open.session.setWindowFocused(true);
        assertTrue(open.writes.isEmpty());
        open.session.setWindowFocused(false);
        assertTrue(open.writes.isEmpty());
        assertEquals(Arrays.asList(true, false), open.backend.focusRequests);

        open.backend.focusEnabled = true;
        open.session.setWindowFocused(true);
        assertEquals("\033[I", new String(open.outbound(), StandardCharsets.UTF_8));
        open.session.setWindowFocused(true);
        assertEquals("\033[I", new String(open.outbound(), StandardCharsets.UTF_8));

        open.session.setWindowFocused(false);
        assertEquals("\033[I\033[O", new String(open.outbound(), StandardCharsets.UTF_8));
        open.session.setWindowFocused(false);
        assertEquals("\033[I\033[O", new String(open.outbound(), StandardCharsets.UTF_8));
        assertEquals(Arrays.asList(true, false, true, false), open.backend.focusRequests);

        open.backend.focusEnabled = false;
        open.session.setWindowFocused(true);
        open.session.setWindowFocused(false);
        assertEquals("\033[I\033[O", new String(open.outbound(), StandardCharsets.UTF_8));
        assertEquals(Arrays.asList(true, false, true, false, true, false),
            open.backend.focusRequests);
    }

    public void testFocusOutAfterEnablingMode1004WithoutPriorFocusIn() {
        OpenSession open = new OpenSession();
        open.session.setWindowFocused(true);
        assertTrue(open.writes.isEmpty());
        open.backend.focusEnabled = true;
        open.session.setWindowFocused(false);
        assertEquals("\033[O", new String(open.outbound(), StandardCharsets.UTF_8));
        assertEquals(Arrays.asList(true, false), open.backend.focusRequests);
    }

    public void testFocusRequiresRunningOpenBackendAndPreservesHostFocusOnResetAndClearsOnExit()
            throws Exception {
        OpenSession stopped = new OpenSession();
        stopped.backend.focusEnabled = true;
        stopped.session.mShellPid = 0;
        stopped.session.setWindowFocused(true);
        stopped.session.setWindowFocused(false);
        assertTrue(stopped.writes.isEmpty());
        assertTrue(stopped.backend.focusRequests.isEmpty());

        OpenSession closed = new OpenSession();
        closed.backend.focusEnabled = true;
        closed.session.mBackendClosed = true;
        closed.session.setWindowFocused(true);
        closed.session.setWindowFocused(false);
        assertTrue(closed.writes.isEmpty());
        assertTrue(closed.backend.focusRequests.isEmpty());

        OpenSession reset = new OpenSession();
        reset.backend.focusEnabled = true;
        reset.session.setWindowFocused(true);
        assertEquals("\033[I", new String(reset.outbound(), StandardCharsets.UTF_8));
        reset.session.reset();
        assertEquals(1, reset.backend.resets);
        reset.backend.focusEnabled = true;
        reset.session.setWindowFocused(true);
        assertEquals(Arrays.asList(true), reset.backend.focusRequests);
        reset.session.setWindowFocused(false);
        assertEquals("\033[I\033[O", new String(reset.outbound(), StandardCharsets.UTF_8));
        assertEquals(Arrays.asList(true, false), reset.backend.focusRequests);

        OpenSession exited = new OpenSession();
        exited.backend.focusEnabled = true;
        exited.session.setWindowFocused(true);
        Method handleExit = TerminalSession.class.getDeclaredMethod("handleExperimentalExit", int.class);
        handleExit.setAccessible(true);
        handleExit.invoke(exited.session, 0);
        exited.session.setWindowFocused(false);
        assertEquals("\033[I", new String(exited.outbound(), StandardCharsets.UTF_8));
        assertEquals(Arrays.asList(true), exited.backend.focusRequests);
    }

    public void testFocusReplyBackpressureIsAtomicAndFifoOrdered() {
        OpenSession ordered = new OpenSession();
        ordered.backend.focusEnabled = true;
        ordered.session.write(bytes("A"), 0, 1);
        ordered.session.setWindowFocused(true);
        ordered.session.write(bytes("B"), 0, 1);
        ordered.session.setWindowFocused(false);
        assertEquals("A\033[IB\033[O", new String(ordered.outbound(), StandardCharsets.UTF_8));

        OpenSession full = new OpenSession();
        full.backend.focusEnabled = true;
        full.session.mOutboundSink = (data, offset, count) -> ByteQueue.OfferResult.FULL;
        byte[] staged = new byte[TerminalSession.OUTBOUND_STAGE_LIMIT];
        Arrays.fill(staged, (byte) 'A');
        full.session.write(staged, 0, staged.length);
        byte[] extra = new byte[4096];
        Arrays.fill(extra, (byte) 'A');
        full.session.write(extra, 0, extra.length);
        full.session.setWindowFocused(true);
        assertTrue(full.writes.isEmpty());
        full.session.mOutboundSink = (data, offset, count) -> {
            byte[] copy = new byte[count];
            System.arraycopy(data, offset, copy, 0, count);
            full.writes.add(copy);
            return ByteQueue.OfferResult.ACCEPTED;
        };
        full.session.write(bytes("Z"), 0, 1);
        String out = new String(full.outbound(), StandardCharsets.UTF_8);
        assertEquals('A', out.charAt(0));
        assertEquals('Z', out.charAt(out.length() - 1));
        assertFalse(out.contains("\033[I"));
        int lengthAfterDrop = out.length();
        full.session.setWindowFocused(false);
        String afterLose = new String(full.outbound(), StandardCharsets.UTF_8);
        assertEquals(lengthAfterDrop + 3, afterLose.length());
        assertTrue(afterLose.endsWith("\033[O"));

        OpenSession flowed = new OpenSession();
        flowed.backend.focusEnabled = true;
        flowed.session.mOutboundSink = (data, offset, count) -> ByteQueue.OfferResult.FULL;
        flowed.session.write(bytes("A"), 0, 1);
        flowed.session.mOutboundSink = (data, offset, count) -> {
            byte[] copy = new byte[count];
            System.arraycopy(data, offset, copy, 0, count);
            flowed.writes.add(copy);
            return ByteQueue.OfferResult.ACCEPTED;
        };
        flowed.session.setWindowFocused(true);
        assertEquals("A\033[I", new String(flowed.outbound(), StandardCharsets.UTF_8));
    }

    public void testHostFocusReplyFollowsPendingParserRepliesUnderBackpressure() {
        OpenSession fifo = new OpenSession();
        fifo.backend.focusEnabled = true;
        fifo.session.mOutboundSink = (data, offset, count) -> ByteQueue.OfferResult.FULL;
        fifo.session.write(bytes("A"), 0, 1);
        fifo.backend.pendingReplies = bytes("\033[?1;2c");
        fifo.session.setWindowFocused(true);
        assertTrue(fifo.writes.isEmpty());
        fifo.session.mOutboundSink = (data, offset, count) -> {
            byte[] copy = new byte[count];
            System.arraycopy(data, offset, copy, 0, count);
            fifo.writes.add(copy);
            return ByteQueue.OfferResult.ACCEPTED;
        };
        fifo.session.write(bytes("Z"), 0, 1);
        assertEquals("A\033[?1;2c\033[IZ", new String(fifo.outbound(), StandardCharsets.UTF_8));
    }

    public void testColorSchemePushAndUnsolicitedReport() {
        OpenSession open = new OpenSession();
        assertTrue(open.backend.colorSchemeUpdates.isEmpty());

        open.session.setColorScheme(true);
        assertEquals(Arrays.asList(true), open.backend.colorSchemeUpdates);
        assertEquals(0, open.backend.colorSchemeReports);
        assertTrue(open.writes.isEmpty());

        open.session.setColorScheme(true);
        assertEquals(Arrays.asList(true), open.backend.colorSchemeUpdates);
        assertTrue(open.writes.isEmpty());

        open.backend.colorSchemeEnabled = true;
        open.session.setColorScheme(false);
        assertEquals(Arrays.asList(true, false), open.backend.colorSchemeUpdates);
        assertEquals(1, open.backend.colorSchemeReports);
        assertEquals("\033[?997;2n", new String(open.outbound(), StandardCharsets.UTF_8));

        open.session.setColorScheme(false);
        assertEquals("\033[?997;2n", new String(open.outbound(), StandardCharsets.UTF_8));

        open.session.setColorScheme(true);
        assertEquals("\033[?997;2n\033[?997;1n",
            new String(open.outbound(), StandardCharsets.UTF_8));

        open.backend.colorSchemeEnabled = false;
        open.session.setColorScheme(false);
        assertEquals(Arrays.asList(true, false, true, false), open.backend.colorSchemeUpdates);
        assertEquals(2, open.backend.colorSchemeReports);
        assertEquals("\033[?997;2n\033[?997;1n",
            new String(open.outbound(), StandardCharsets.UTF_8));

        open.session.mBackendClosed = true;
        open.session.setColorScheme(true);
        assertEquals(Arrays.asList(true, false, true, false), open.backend.colorSchemeUpdates);
        assertTrue(open.session.mBackendClosed);
    }

    public void testColorSchemeResetReappliesWithoutReportAndQueryReplyStaysOrdered() {
        OpenSession reset = new OpenSession();
        reset.backend.colorSchemeEnabled = true;
        reset.session.setColorScheme(true);
        assertEquals(1, reset.backend.colorSchemeReports);
        reset.session.reset();
        assertEquals(1, reset.backend.resets);
        assertEquals(Arrays.asList(true, true), reset.backend.colorSchemeUpdates);
        assertEquals(1, reset.backend.colorSchemeReports);
        assertEquals("\033[?997;1n", new String(reset.outbound(), StandardCharsets.UTF_8));

        OpenSession query = new OpenSession();
        query.session.write(bytes("A"), 0, 1);
        query.backend.pendingReplies = bytes("\033[?997;1n");
        query.sync();
        assertEquals("A\033[?997;1n", new String(query.outbound(), StandardCharsets.UTF_8));

        OpenSession queued = new OpenSession();
        queued.session.mOutboundSink = (data, offset, count) -> ByteQueue.OfferResult.FULL;
        queued.session.write(bytes("A"), 0, 1);
        queued.backend.pendingReplies = bytes("\033[?997;1n");
        queued.sync();
        assertTrue(queued.writes.isEmpty());
        queued.session.mOutboundSink = (data, offset, count) -> {
            byte[] copy = new byte[count];
            System.arraycopy(data, offset, copy, 0, count);
            queued.writes.add(copy);
            return ByteQueue.OfferResult.ACCEPTED;
        };
        queued.session.write(bytes("B"), 0, 1);
        assertEquals("A\033[?997;1nB", new String(queued.outbound(), StandardCharsets.UTF_8));
    }

    public void testTerminalColorsPushOnInitChangeAndReset() {
        OpenSession open = new OpenSession();
        assertEquals(1, open.initialSetColorsCalls);
        assertTrue(Arrays.equals(TerminalColors.COLOR_SCHEME.mDefaultColors, open.initialColors));

        int[] first = palette(1);
        open.session.setTerminalColors(first);
        assertEquals(2, open.backend.setColorsCalls);
        assertTrue(Arrays.equals(first, open.backend.lastColors));

        first[0] = 0xffabcdef;
        assertTrue(Arrays.equals(palette(1), open.backend.lastColors));

        int[] same = palette(1);
        open.session.setTerminalColors(same);
        assertEquals(2, open.backend.setColorsCalls);

        int[] second = palette(2);
        open.session.setTerminalColors(second);
        assertEquals(3, open.backend.setColorsCalls);
        assertTrue(Arrays.equals(second, open.backend.lastColors));

        try {
            open.session.setTerminalColors(new int[10]);
            fail("Invalid color array length must be rejected");
        } catch (IllegalArgumentException expected) {
            assertEquals(3, open.backend.setColorsCalls);
        }

        open.session.reset();
        assertEquals(1, open.backend.resets);
        assertEquals(4, open.backend.setColorsCalls);
        assertTrue(Arrays.equals(second, open.backend.lastColors));
    }

    public void testResetReappliesDefaultPaletteWithoutExplicitSetTerminalColors() {
        int[] originalDefaults = TerminalColors.COLOR_SCHEME.mDefaultColors.clone();
        try {
            OpenSession open = new OpenSession();
            assertEquals(1, open.initialSetColorsCalls);
            assertTrue(Arrays.equals(originalDefaults, open.initialColors));
            TerminalColors.COLOR_SCHEME.mDefaultColors[0] = 0xff123456;
            open.session.reset();
            assertEquals(1, open.backend.resets);
            assertEquals(2, open.backend.setColorsCalls);
            assertTrue(Arrays.equals(originalDefaults, open.backend.lastColors));
            open.session.setTerminalColors(originalDefaults);
            assertEquals(2, open.backend.setColorsCalls);
        } finally {
            System.arraycopy(originalDefaults, 0, TerminalColors.COLOR_SCHEME.mDefaultColors, 0,
                originalDefaults.length);
        }
    }

    public void testColorsAndSchemeSetBeforeBackendCreationArePushedAtInit() {
        FakeBackend backend = new FakeBackend();
        TerminalSessionClient client = (TerminalSessionClient) Proxy.newProxyInstance(
            TerminalSessionClient.class.getClassLoader(),
            new Class<?>[]{TerminalSessionClient.class},
            (proxy, method, args) -> {
                if (method.getReturnType() == boolean.class) return false;
                if (method.getReturnType() == int.class) return 0;
                return null;
            });
        TerminalSession session = new TerminalSession("/system/bin/sh", "/",
            new String[]{"/system/bin/sh"}, new String[0], 10, client,
            (output, columns, rows, cellWidth, cellHeight, transcriptRows, sessionClient) -> backend);
        int[] colors = palette(7);
        session.setTerminalColors(colors);
        session.setColorScheme(true);
        try {
            session.updateSize(80, 24, 8, 16);
            fail("Native spawn must fail in JVM unit tests");
        } catch (RuntimeException | Error expected) {
            // Expected before the fake backend can be used without a PTY.
        }
        assertEquals(1, backend.setColorsCalls);
        assertTrue(Arrays.equals(colors, backend.lastColors));
        assertEquals(Arrays.asList(true), backend.colorSchemeUpdates);
        assertEquals(0, backend.colorSchemeReports);
    }

    public void testJavaBackendFocusAndColorNoOp() {
        JavaSessionBackend backend = new JavaSessionBackend(new NullOutput(), 10, 4, 8, 16, 10, null);
        try {
            assertNull(backend.encodeFocus(true));
            assertNull(backend.encodeFocus(false));
            assertNull(backend.encodeColorScheme());
            backend.setColorScheme(true);
            backend.setColors(palette(3));
            byte[] bytes = "\033[?1004h\033[?2031h\033[?996n".getBytes(StandardCharsets.UTF_8);
            backend.feed(bytes, bytes.length);
            assertEquals(0, backend.drainReplies().length);
            assertNull(backend.encodeFocus(true));
            assertNull(backend.encodeColorScheme());
        } finally {
            backend.close();
        }
    }
}
