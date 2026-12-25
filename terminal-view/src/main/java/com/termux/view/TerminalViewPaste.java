package com.termux.view;

import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalViewport;

/** Paste transformation applied before writing clipboard text to a terminal session. */
final class TerminalViewPaste {

    private TerminalViewPaste() {
    }

    /** Strip escape/C1 controls and normalize newlines, matching the Java emulator paste policy. */
    static String sanitize(String text) {
        // Retained legacy helper matching TerminalSession's Java-backend paste transform.
        return text.replaceAll("(\u001B|[\u0080-\u009F])", "").replaceAll("\r?\n", "\r");
    }

    static void paste(TerminalSession session, TerminalViewport viewport, String text) {
        session.pasteText(text);
    }

}
