package com.termux.terminal;

public class JavaAdapterViewportTest extends TerminalTestCase {

    public void testJavaBackendViewportIsEmulator() {
        withTerminalSized(8, 2);
        SessionBackend backend = SessionBackendFactory.JAVA.create(mOutput, 8, 2, 13, 15, 8, null);
        assertSame(backend.getEmulator(), backend.getViewport());
        assertNotNull(backend.getViewport());
        backend.close();
    }

    public void testEmulatorImplementsViewportAndDelegatesText() {
        withTerminalSized(8, 2);
        TerminalViewport viewport = mTerminal;
        enterString("abc\033[?2004h");
        assertEquals("abc", viewport.getSelectedText(0, 0, 2, 0));
        assertEquals("abc", viewport.getTranscriptTextWithoutJoinedLines());
        assertEquals("abc", viewport.getTranscriptTextWithFullLinesJoined());
        assertEquals("abc", viewport.getWordAtLocation(1, 0));
        assertNull(viewport.getHyperlinkAt(1, 0));
        assertSame(mTerminal.mColors, viewport.getColors());
        assertTrue(viewport.isBracketedPasteMode());
        assertNull(viewport.getTerminalBitmap(TextStyle.NORMAL));
        enterString("\033[?2004l");
        assertFalse(viewport.isBracketedPasteMode());
    }

    public void testRowsAndHistoryCoordinates() {
        withTerminalSized(4, 2);
        enterString("a\r\nb\r\nc");
        TerminalViewport viewport = mTerminal;
        assertEquals(viewport.getActiveRows(), viewport.getActiveTranscriptRows() + viewport.getRows());
        assertNotNull(viewport.getRow(-1));
        assertNull(viewport.getRow(-viewport.getActiveTranscriptRows() - 1));
        assertNotNull(viewport.getRow(0));
        assertNull(viewport.getRow(viewport.getRows()));

        TerminalCellRow row = viewport.getRow(0);
        assertNotNull(row);
        assertTrue(row.getSpaceUsed() > 0);
        assertSame(row, viewport.getRow(0));
        assertTrue(row.getText().length >= row.getSpaceUsed());
    }

    public void testRowReportsWrappedFlag() {
        withTerminalSized(4, 2);
        enterString("abcdefgh");
        TerminalCellRow row = mTerminal.getRow(0);
        assertNotNull(row);
        assertTrue(row.isLineWrapped());
        assertFalse(mTerminal.getRow(1).isLineWrapped());
    }

}
