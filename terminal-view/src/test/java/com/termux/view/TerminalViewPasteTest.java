package com.termux.view;

import junit.framework.TestCase;

public class TerminalViewPasteTest extends TestCase {

    public void testSanitizeStripsEscapeAndC1Controls() {
        assertEquals("ab", TerminalViewPaste.sanitize("a\u001Bb"));
        assertEquals("ab", TerminalViewPaste.sanitize("a\u009Bb"));
        assertEquals("ab", TerminalViewPaste.sanitize("a\u0080\u009Fb"));
    }

    public void testSanitizeNormalizesNewlinesToCarriageReturns() {
        assertEquals("a\rb", TerminalViewPaste.sanitize("a\nb"));
        assertEquals("a\rb", TerminalViewPaste.sanitize("a\r\nb"));
        assertEquals("a\r\rb", TerminalViewPaste.sanitize("a\r\rb"));
    }

    public void testSanitizeKeepsRegularText() {
        assertEquals("ls -la", TerminalViewPaste.sanitize("ls -la"));
    }

}
