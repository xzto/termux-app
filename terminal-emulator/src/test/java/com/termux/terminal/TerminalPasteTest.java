package com.termux.terminal;

import junit.framework.TestCase;

public class TerminalPasteTest extends TestCase {

    private static String repeat(char c, int count) {
        StringBuilder value = new StringBuilder(count);
        for (int i = 0; i < count; i++) value.append(c);
        return value.toString();
    }

    public void testExceedsLimitUsesUtf8Bytes() {
        assertFalse(TerminalPaste.exceedsLimit(repeat('a', TerminalPaste.MAX_TEXT_BYTES)));
        assertTrue(TerminalPaste.exceedsLimit(repeat('a', TerminalPaste.MAX_TEXT_BYTES + 1)));
        assertFalse(TerminalPaste.exceedsLimit(repeat('\u00E9', TerminalPaste.MAX_TEXT_BYTES / 2)));
        assertTrue(TerminalPaste.exceedsLimit(repeat('\u00E9', TerminalPaste.MAX_TEXT_BYTES / 2 + 1)));
        assertTrue(TerminalPaste.exceedsLimit(null));
    }

    public void testImageLimitRejectsNullOrEmptyAndOversize() {
        assertEquals(1024 * 1024, TerminalPaste.MAX_IMAGE_BYTES);
        assertTrue(TerminalPaste.exceedsImageLimit(null));
        assertTrue(TerminalPaste.exceedsImageLimit(new byte[0]));
        assertTrue(TerminalPaste.exceedsImageLimit(new byte[TerminalPaste.MAX_IMAGE_BYTES + 1]));
        assertFalse(TerminalPaste.exceedsImageLimit(new byte[TerminalPaste.MAX_IMAGE_BYTES]));
    }

}
