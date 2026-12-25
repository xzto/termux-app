package com.termux.terminal;

import java.nio.charset.StandardCharsets;

/** Shared clipboard paste policy. */
final class TerminalPaste {

    static final int MAX_TEXT_BYTES = 64 * 1024;
    static final int MAX_IMAGE_BYTES = 1024 * 1024;

    private TerminalPaste() {
    }

    /** Reject oversized pastes before any backend work; all backends use UTF-8 byte length. */
    static boolean exceedsLimit(String text) {
        if (text == null) return true;
        if (text.length() > MAX_TEXT_BYTES) return true;
        return text.getBytes(StandardCharsets.UTF_8).length > MAX_TEXT_BYTES;
    }

    /** Raw PNG pastes must be non-empty and within the native 1 MiB image cap. */
    static boolean exceedsImageLimit(byte[] imagePng) {
        return imagePng == null || imagePng.length == 0
            || imagePng.length > MAX_IMAGE_BYTES;
    }

}
