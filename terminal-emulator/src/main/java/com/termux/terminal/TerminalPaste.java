package com.termux.terminal;

import java.nio.charset.StandardCharsets;

/** Shared clipboard paste policy for the default Java backend. */
final class TerminalPaste {

    static final int MAX_TEXT_BYTES = 64 * 1024;

    private static final String BRACKETED_PREFIX = "\033[200~";
    private static final String BRACKETED_SUFFIX = "\033[201~";

    private TerminalPaste() {
    }

    /** Reject oversized pastes before any backend work; all backends use UTF-8 byte length. */
    static boolean exceedsLimit(String text) {
        if (text == null) return true;
        if (text.length() > MAX_TEXT_BYTES) return true;
        return text.getBytes(StandardCharsets.UTF_8).length > MAX_TEXT_BYTES;
    }

    /** Strip controls and normalize newlines, then optionally frame mode 2004 once. */
    static String encodeJava(String text, boolean bracketed) {
        String sanitized = sanitize(text);
        if (!bracketed) return sanitized;
        return BRACKETED_PREFIX + sanitized + BRACKETED_SUFFIX;
    }

    /** Match the legacy Java paste policy while also dropping remaining C0/DEL/C1 controls. */
    static String sanitize(String text) {
        StringBuilder result = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\r') {
                if (i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                result.append('\r');
            } else if (c == '\n') {
                result.append('\r');
            } else if (c == '\t') {
                result.append(c);
            } else if (c < 0x20 || c == 0x7F || (c >= 0x80 && c <= 0x9F)) {
                // Skip ESC, other C0 controls, DEL and C1 controls.
            } else {
                result.append(c);
            }
        }
        return result.toString();
    }

}
