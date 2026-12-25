package com.termux.terminal;

import junit.framework.TestCase;

public class TerminalPasteTest extends TestCase {

    private static String repeat(char c, int count) {
        StringBuilder value = new StringBuilder(count);
        for (int i = 0; i < count; i++) value.append(c);
        return value.toString();
    }

    public void testSanitizeStripsUnsafeControlsAndNormalizesNewlines() {
        assertEquals("ab", TerminalPaste.sanitize("a\u001Bb"));
        assertEquals("ab", TerminalPaste.sanitize("a\u009Bb"));
        assertEquals("ab", TerminalPaste.sanitize("a\u0080\u009Fb"));
        assertEquals("ab", TerminalPaste.sanitize("a\u0000\u0007\u0008\u007Fb"));
        assertEquals("a\tb\rc\rd", TerminalPaste.sanitize("a\tb\nc\r\nd"));
        assertEquals("ls -la", TerminalPaste.sanitize("ls -la"));
    }

    public void testEncodeJavaBracketedOnOffWithoutDoubleWrapping() {
        assertEquals("a\rb", TerminalPaste.encodeJava("a\nb", false));
        assertEquals("\033[200~a\rb\033[201~", TerminalPaste.encodeJava("a\nb", true));
        assertEquals("\033[200~[200~x\033[201~", TerminalPaste.encodeJava("\033[200~x", true));
    }

    public void testExceedsLimitUsesUtf8Bytes() {
        assertFalse(TerminalPaste.exceedsLimit(repeat('a', TerminalPaste.MAX_TEXT_BYTES)));
        assertTrue(TerminalPaste.exceedsLimit(repeat('a', TerminalPaste.MAX_TEXT_BYTES + 1)));
        assertFalse(TerminalPaste.exceedsLimit(repeat('\u00E9', TerminalPaste.MAX_TEXT_BYTES / 2)));
        assertTrue(TerminalPaste.exceedsLimit(repeat('\u00E9', TerminalPaste.MAX_TEXT_BYTES / 2 + 1)));
        assertTrue(TerminalPaste.exceedsLimit(null));
    }

}
