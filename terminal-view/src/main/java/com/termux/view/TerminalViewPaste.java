package com.termux.view;

import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalViewport;

/** Paste transformation applied before writing clipboard text to a terminal session. */
final class TerminalViewPaste {

    private TerminalViewPaste() {
    }

    /** Strip escape/C1 controls and normalize newlines, matching the Java emulator paste policy. */
    static String sanitize(String text) {
        // shortcut: mirrors TerminalEmulator.paste until TerminalSession owns the paste policy
        return text.replaceAll("(\u001B|[\u0080-\u009F])", "").replaceAll("\r?\n", "\r");
    }

    static void paste(TerminalSession session, TerminalViewport viewport, String text) {
        String sanitized = sanitize(text);
        boolean bracketed = viewport.isBracketedPasteMode();
        if (bracketed) session.write("\033[200~");
        session.write(sanitized);
        if (bracketed) session.write("\033[201~");
    }

}
