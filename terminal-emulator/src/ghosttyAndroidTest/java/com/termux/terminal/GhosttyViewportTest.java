package com.termux.terminal;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import junit.framework.TestCase;

/** Native-backed viewport contract tests over the Ghostty session backend. */
public class GhosttyViewportTest extends TestCase {

    private static void feed(SessionBackend backend, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        backend.feed(bytes, bytes.length);
    }

    private static SessionBackend backend(int columns, int rows) {
        return GhosttySessionBackend.FACTORY.create(null, columns, rows, 8, 16, 100, null);
    }

    private static String rowText(TerminalViewport viewport, int row) {
        TerminalCellRow cellRow = viewport.getRow(row);
        return cellRow == null ? null : new String(cellRow.getText(), 0, cellRow.getSpaceUsed());
    }

    public void testTextStylesSelectionAndWord() {
        try (SessionBackend backend = backend(12, 4)) {
            TerminalViewport viewport = backend.getViewport();
            assertNotNull(viewport);
            assertEquals(12, viewport.getColumns());
            assertEquals(4, viewport.getRows());
            feed(backend, "\033[1;31;44mhello\033[0m world\r\n");
            TerminalCellRow row = viewport.getRow(0);
            assertNotNull(row);
            assertEquals("hello world", rowText(viewport, 0).trim());
            assertFalse(row.isLineWrapped());
            long style = row.getStyle(0);
            assertTrue((TextStyle.decodeEffect(style) & TextStyle.CHARACTER_ATTRIBUTE_BOLD) != 0);
            assertEquals(1, TextStyle.decodeForeColor(style));
            assertEquals(4, TextStyle.decodeBackColor(style));
            style = row.getStyle(6);
            assertFalse((TextStyle.decodeEffect(style) & TextStyle.CHARACTER_ATTRIBUTE_BOLD) != 0);
            assertEquals("hello", viewport.getSelectedText(0, 0, 4, 0));
            assertEquals("world", viewport.getWordAtLocation(6, 0));
            assertTrue(viewport.getTranscriptTextWithoutJoinedLines().contains("hello world"));
            assertEquals("", viewport.getWordAtLocation(50, 0));
            assertNull(viewport.getRow(-1));
            assertNull(viewport.getRow(4));
        }
    }

    public void testWideCombiningWrapAndSelection() {
        try (SessionBackend backend = backend(10, 4)) {
            TerminalViewport viewport = backend.getViewport();
            feed(backend, "中A\u0301\r\n0123456789X");
            TerminalCellRow row = viewport.getRow(0);
            assertNotNull(row);
            assertEquals("中A\u0301", rowText(viewport, 0).trim());
            assertEquals("中", viewport.getSelectedText(0, 0, 0, 0));
            assertEquals("中A\u0301", viewport.getSelectedText(0, 0, 2, 0));
            assertTrue(viewport.getRow(1).isLineWrapped());
            assertTrue(rowText(viewport, 2).startsWith("X"));
            assertTrue(viewport.getTranscriptTextWithFullLinesJoined().contains("0123456789X"));
        }
    }

    public void testCompactRowColumnWidthMap() {
        try (SessionBackend backend = backend(10, 4)) {
            TerminalViewport viewport = backend.getViewport();
            String flag = "\uD83C\uDDFA\uD83C\uDDF8";
            feed(backend, "\033[1;1HA\u0301\033[1;3H" + flag + "\033[1;6H\u4e2d\033[1;9HB");
            TerminalCellRow row = viewport.getRow(0);
            assertNotNull(row);
            assertEquals(1, row.getColumnWidth(0));
            assertEquals("A\u0301", cellText(row, 0));
            assertEquals(2, row.getColumnWidth(2));
            assertEquals(0, row.getColumnWidth(3));
            assertEquals(row.findStartOfColumn(2), row.findStartOfColumn(3));
            assertEquals(flag, cellText(row, 2));
            assertEquals(2, row.getColumnWidth(5));
            assertEquals(0, row.getColumnWidth(6));
            assertEquals("\u4e2d", cellText(row, 5));
            assertEquals(1, row.getColumnWidth(8));
            assertEquals("B", cellText(row, 8));

            int coveredColumns = 0;
            for (int column = 0; column < viewport.getColumns(); column++) {
                int width = row.getColumnWidth(column);
                assertTrue(width >= 0 && width <= 2);
                if (width > 0) coveredColumns += width;
                int start = row.findStartOfColumn(column);
                assertTrue(start >= 0 && start <= row.getSpaceUsed());
            }
            assertEquals(viewport.getColumns(), coveredColumns);
        }
    }

    private static String cellText(TerminalCellRow row, int column) {
        int start = row.findStartOfColumn(column);
        int width = row.getColumnWidth(column);
        int end = row.findStartOfColumn(column + width);
        return new String(row.getText(), start, end - start);
    }

    public void testHistoryScrollAndTranscript() {
        try (SessionBackend backend = backend(10, 3)) {
            TerminalViewport viewport = backend.getViewport();
            for (int i = 0; i < 8; i++) feed(backend, "L" + i + "\r\n");
            int history = viewport.getActiveTranscriptRows();
            assertTrue(history > 0);
            assertEquals(history + 3, viewport.getActiveRows());
            assertEquals(0, viewport.getTopRow());
            assertTrue(viewport.getScrollCounter() > 0);
            viewport.clearScrollCounter();
            assertEquals(0, viewport.getScrollCounter());
            viewport.setTopRow(-1);
            assertEquals(-1, viewport.getTopRow());
            viewport.setTopRow(-1000);
            assertEquals(-history, viewport.getTopRow());
            viewport.setTopRow(1000);
            assertEquals(0, viewport.getTopRow());
            String transcript = viewport.getTranscriptTextWithoutJoinedLines();
            assertTrue(transcript.contains("L0"));
            assertTrue(transcript.contains("L7"));
            assertFalse(viewport.isAutoScrollDisabled());
            viewport.toggleAutoScrollDisabled();
            assertTrue(viewport.isAutoScrollDisabled());
        }
    }

    public void testModesCursorColorsAndResize() {
        try (SessionBackend backend = backend(10, 4)) {
            TerminalViewport viewport = backend.getViewport();
            assertTrue(viewport.isCursorEnabled());
            assertTrue(viewport.shouldCursorBeVisible());
            viewport.setCursorBlinkingEnabled(true);
            viewport.setCursorBlinkState(false);
            assertFalse(viewport.shouldCursorBeVisible());
            viewport.setCursorBlinkState(true);
            assertTrue(viewport.shouldCursorBeVisible());

            feed(backend, "\033[?1049h\033[?5h\033[?1000h\033[?1h\033[?66h\033[?2004h\033[3;4H\033[3 q");
            assertTrue(viewport.isAlternateBufferActive());
            assertTrue(viewport.isReverseVideo());
            assertTrue(viewport.isMouseTrackingActive());
            assertTrue(viewport.isCursorKeysApplicationMode());
            assertTrue(viewport.isKeypadApplicationMode());
            assertTrue(viewport.isBracketedPasteMode());
            assertEquals(3, viewport.getCursorCol());
            assertEquals(2, viewport.getCursorRow());
            assertEquals(TerminalEmulator.TERMINAL_CURSOR_STYLE_UNDERLINE, viewport.getCursorStyle());

            feed(backend, "\033]4;1;#010203\033\\\033]10;#112233\033\\\033]11;#445566\033\\");
            TerminalColors colors = viewport.getColors();
            assertEquals(0xff010203, colors.mCurrentColors[1]);
            assertEquals(0xff112233, colors.mCurrentColors[TextStyle.COLOR_INDEX_FOREGROUND]);
            assertEquals(0xff445566, colors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND]);

            backend.resize(20, 5, 9, 18);
            assertEquals(20, viewport.getColumns());
            assertEquals(5, viewport.getRows());

            // Ghostty keeps mode 5 (reverse video) across alternate screen switches.
            feed(backend, "\033[?5l\033[?1049l");
            assertFalse(viewport.isAlternateBufferActive());
            assertFalse(viewport.isReverseVideo());
            // Images are unsupported by this backend.
            assertNull(viewport.getTerminalBitmap(0));
            assertNull(viewport.getSixelRect(0));
            assertNotNull(viewport.getSixelRect(0, null));
            viewport.setSixelRect(0, null, new android.graphics.Rect());
            viewport.sendMouseEvent(TerminalEmulator.MOUSE_LEFT_BUTTON, 2, 2, true);
        }
    }

    public void testPublicFactoryAndRuntimeSupport() {
        assertTrue(GhosttyBackendFactory.isRuntimeSupported());
        SessionBackendFactory factory = GhosttyBackendFactory.getFactory();
        assertNotNull(factory);
        try (SessionBackend backend = factory.create(null, 10, 4, 8, 16, 100, null)) {
            assertNotNull(backend.getViewport());
        }
    }

    public void testBellAndColorEvents() {
        java.util.List<String> events = new java.util.ArrayList<>();
        TerminalOutput output = new TerminalOutput() {
            @Override public void write(byte[] data, int offset, int count) { }
            @Override public void titleChanged(String oldTitle, String newTitle) { }
            @Override public void onCopyTextToClipboard(String text) { }
            @Override public void onPasteTextFromClipboard() { }
            @Override public void onBell() { events.add("bell"); }
            @Override public void onColorsChanged() { events.add("colors"); }
        };
        try (SessionBackend backend = GhosttySessionBackend.FACTORY.create(output, 10, 4, 8, 16, 100, null)) {
            feed(backend, "\007");
            feed(backend, "\033]4;1;#010203\033\\");
            assertEquals(java.util.Arrays.asList("bell", "colors"), events);
        }
    }

    public void testRetainedDisplayAfterCompletionAndClose() {
        SessionBackend backend = backend(20, 8);
        TerminalViewport viewport = backend.getViewport();
        for (int i = 0; i < 10; i++) feed(backend, "LINE" + i + "\r\n");
        feed(backend, "SECOND\033]4;2;#010203\033\\\033]10;#112233\033\\\033[3;4H\033[6 q");
        viewport.setTopRow(-1);
        assertEquals(-1, viewport.getTopRow());
        int history = viewport.getActiveTranscriptRows();
        assertTrue(history > 0);
        backend.complete(0);
        viewport.setTopRow(-1);
        assertEquals(-1, viewport.getTopRow());
        backend.close();
        backend.close();
        backend.resize(40, 12, 9, 18);
        backend.reset();
        assertEquals(20, viewport.getColumns());
        assertEquals(8, viewport.getRows());
        assertEquals("SECOND", viewport.getSelectedText(0, 7, 12, 7).trim());
        assertTrue(viewport.getTranscriptTextWithoutJoinedLines().contains("Process completed"));
        assertTrue(viewport.getTranscriptTextWithFullLinesJoined().contains("LINE0"));
        assertTrue(viewport.getTranscriptTextWithFullLinesJoined().contains("LINE9"));
        assertEquals(TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR, viewport.getCursorStyle());
        assertEquals(0xff010203, viewport.getColors().mCurrentColors[2]);
        assertEquals(0xff112233, viewport.getColors().mCurrentColors[TextStyle.COLOR_INDEX_FOREGROUND]);
        assertEquals(-1, viewport.getTopRow());
        assertEquals(history, viewport.getActiveTranscriptRows());
        viewport.setTopRow(-history);
        assertEquals(-history, viewport.getTopRow());
        viewport.setTopRow(0);
        assertEquals(0, viewport.getTopRow());
        viewport.clearScrollCounter();
        assertEquals(0, viewport.getScrollCounter());
        assertNotNull(viewport.getRow(0));
        assertNull(viewport.getRow(viewport.getRows()));
    }

    public void testMouseReportsModesModifiersLifecycleAndQuery() {
        final ByteArrayOutputStream writes = new ByteArrayOutputStream();
        TerminalOutput output = new TerminalOutput() {
            @Override public void write(byte[] data, int offset, int count) {
                writes.write(data, offset, count);
            }
            @Override public void titleChanged(String oldTitle, String newTitle) { }
            @Override public void onCopyTextToClipboard(String text) { }
            @Override public void onPasteTextFromClipboard() { }
            @Override public void onBell() { }
            @Override public void onColorsChanged() { }
        };
        SessionBackend backend = GhosttySessionBackend.FACTORY.create(output, 10, 4, 8, 16, 100, null);
        TerminalViewport viewport = backend.getViewport();
        String sgrPress = "\033[<20;2;2M";
        String sgrRelease = "\033[<0;2;2m";
        String sgrMotion = "\033[<32;3;1M";
        String sgrWheel = "\033[<64;2;2M";
        String sgrBounds = "\033[<0;1;1M";
        String urxvtPress = "\033[32;2;2M";
        feed(backend, "\033[?1000h\033[?1002h\033[?1006h");
        viewport.sendMouseEvent(TerminalEmulator.MOUSE_LEFT_BUTTON, 2, 2, true,
            TerminalKeyEvent.MOD_SHIFT | TerminalKeyEvent.MOD_CTRL);
        assertEquals(sgrPress, new String(writes.toByteArray(), StandardCharsets.UTF_8));
        writes.reset();
        viewport.sendMouseEvent(TerminalEmulator.MOUSE_LEFT_BUTTON, 2, 2, false);
        assertEquals(sgrRelease, new String(writes.toByteArray(), StandardCharsets.UTF_8));
        writes.reset();
        viewport.sendMouseEvent(TerminalEmulator.MOUSE_LEFT_BUTTON_MOVED, 3, 1, true);
        assertEquals(sgrMotion, new String(writes.toByteArray(), StandardCharsets.UTF_8));
        writes.reset();
        viewport.sendMouseEvent(TerminalEmulator.MOUSE_WHEELUP_BUTTON, 2, 2, true);
        assertEquals(sgrWheel, new String(writes.toByteArray(), StandardCharsets.UTF_8));
        writes.reset();
        viewport.sendMouseEvent(TerminalEmulator.MOUSE_LEFT_BUTTON, 0, 0, true);
        assertEquals(sgrBounds, new String(writes.toByteArray(), StandardCharsets.UTF_8));
        writes.reset();

        feed(backend, "\033[?1006l\033[?1015h");
        viewport.sendMouseEvent(TerminalEmulator.MOUSE_LEFT_BUTTON, 2, 2, true);
        assertEquals(urxvtPress, new String(writes.toByteArray(), StandardCharsets.UTF_8));
        writes.reset();
        feed(backend, "\033[?1000l\033[?1002l");
        viewport.sendMouseEvent(TerminalEmulator.MOUSE_LEFT_BUTTON, 2, 2, true);
        assertEquals(0, writes.size());

        feed(backend, "\033[?1000h\033[?1006h");
        backend.complete(0);
        writes.reset();
        viewport.sendMouseEvent(TerminalEmulator.MOUSE_LEFT_BUTTON, 2, 2, true);
        assertEquals(0, writes.size());
        backend.close();
        viewport.sendMouseEvent(TerminalEmulator.MOUSE_LEFT_BUTTON, 2, 2, true);
        assertEquals(0, writes.size());
    }

    public void testMouseEncodeAndClosed() {
        GhosttyVt vt = new GhosttyVt(10, 4, 8, 16);
        String modes = "\033[?1002h\033[?1006h";
        byte[] modeBytes = modes.getBytes(StandardCharsets.UTF_8);
        vt.feed(modeBytes, 0, modeBytes.length);
        byte[] encoded = vt.encodeMouse(GhosttyVt.MOUSE_ACTION_PRESS,
            GhosttyVt.MOUSE_BUTTON_LEFT, TerminalKeyEvent.MOD_ALT, 3, 2);
        assertEquals("\033[<8;3;2M", new String(encoded, StandardCharsets.UTF_8));
        byte[] motion = vt.encodeMouse(GhosttyVt.MOUSE_ACTION_MOTION,
            GhosttyVt.MOUSE_BUTTON_LEFT, 0, 4, 2);
        assertEquals("\033[<32;4;2M", new String(motion, StandardCharsets.UTF_8));
        assertEquals(0, vt.encodeMouse(GhosttyVt.MOUSE_ACTION_MOTION,
            GhosttyVt.MOUSE_BUTTON_LEFT, 0, 4, 2).length);
        vt.close();
        try {
            vt.encodeMouse(GhosttyVt.MOUSE_ACTION_PRESS, GhosttyVt.MOUSE_BUTTON_LEFT, 0, 1, 1);
            fail("expected closed encode to fail");
        } catch (IllegalStateException expected) { }
    }

    public void testHyperlinkHitTestScrollAndReset() {
        try (SessionBackend backend = backend(10, 3)) {
            TerminalViewport viewport = backend.getViewport();
            String link = "https://example.com/link";
            feed(backend, "\033[H\033]8;;" + link + "\033\\L0\033]8;;\033\\");
            assertEquals(link, viewport.getHyperlinkAt(0, 0));
            assertNull(viewport.getHyperlinkAt(1, 0));
            assertNull(viewport.getHyperlinkAt(-1, 0));
            assertNull(viewport.getHyperlinkAt(10, 0));
            assertNull(viewport.getHyperlinkAt(0, 3));

            feed(backend, "\r\nL1\r\nL2\r\nL3\r\nL4\r\nL5\r\nL6\r\nL7");
            int history = viewport.getActiveTranscriptRows();
            assertTrue(history > 0);
            assertEquals(0, viewport.getTopRow());
            assertNull(viewport.getHyperlinkAt(0, -history));
            assertNull(viewport.getHyperlinkAt(0, 0));

            viewport.setTopRow(-history);
            assertEquals(link, viewport.getHyperlinkAt(0, -history));
            assertNull(viewport.getHyperlinkAt(0, -history - 1));
            assertNull(viewport.getHyperlinkAt(0, -history + 3));
            viewport.setTopRow(0);
            assertNull(viewport.getHyperlinkAt(0, -history));

            backend.reset();
            assertNull(viewport.getHyperlinkAt(0, 0));
            feed(backend, "\033[H\033]8;;https://reset.example/\033\\X\033]8;;\033\\");
            assertEquals("https://reset.example/", viewport.getHyperlinkAt(0, 0));
            backend.reset();
            assertNull(viewport.getHyperlinkAt(0, 0));

            feed(backend, "\033[H\033]8;;https://ris.example/\033\\Y\033]8;;\033\\");
            assertEquals("https://ris.example/", viewport.getHyperlinkAt(0, 0));
            feed(backend, "\033c");
            assertNull(viewport.getHyperlinkAt(0, 0));
        }
    }
}
