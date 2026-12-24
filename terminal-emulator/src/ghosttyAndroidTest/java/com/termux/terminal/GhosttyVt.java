package com.termux.terminal;

import java.nio.charset.StandardCharsets;

/**
 * Test-only owner. A handle must never escape the lock protecting close().
 * Drain replies after construction and each mutation. A mutation reporting failure
 * may already have consumed input or changed state; never replay it.
 */
final class GhosttyVt implements AutoCloseable {
    static {
        System.loadLibrary("termux-ghostty");
    }

    private long handle;

    GhosttyVt(int cols, int rows) {
        this(cols, rows, 8, 16);
    }

    GhosttyVt(int cols, int rows, int cellWidth, int cellHeight) {
        checkSize(cols, rows, cellWidth, cellHeight);
        handle = nativeCreate(cols, rows, cellWidth, cellHeight);
        if (handle == 0) throw new IllegalStateException("Cannot create Ghostty VT");
    }

    private static void checkSize(int cols, int rows) {
        if (cols < 1 || cols > 512 || rows < 1 || rows > 512)
            throw new IllegalArgumentException("Grid dimensions must be 1..512");
    }

    private static void checkSize(int cols, int rows, int cellWidth, int cellHeight) {
        checkSize(cols, rows);
        if (cellWidth < 1 || cellHeight < 1 || cellWidth > Integer.MAX_VALUE / cols ||
            cellHeight > Integer.MAX_VALUE / rows)
            throw new IllegalArgumentException("Invalid cell pixel dimensions");
    }

    private long requireOpen() {
        if (handle == 0) throw new IllegalStateException("VT is closed");
        return handle;
    }

    synchronized void feed(byte[] bytes, int offset, int length) {
        long vt = requireOpen();
        if (offset < 0 || length < 0 || offset > bytes.length - length)
            throw new IndexOutOfBoundsException();
        if (length > 65536) throw new IllegalArgumentException("Feed exceeds 64 KiB");
        if (length > 0 && !nativeFeed(vt, bytes, offset, length))
            throw new IllegalStateException("VT reply buffer overflow after input consumption");
    }

    synchronized void resize(int cols, int rows) {
        resize(cols, rows, 8, 16);
    }

    synchronized void resize(int cols, int rows, int cellWidth, int cellHeight) {
        long vt = requireOpen();
        checkSize(cols, rows, cellWidth, cellHeight);
        if (!nativeResize(vt, cols, rows, cellWidth, cellHeight))
            throw new IllegalStateException("VT resize failed or reply buffer overflow after mutation");
    }

    /** Drop partial input too, retaining geometry and queued replies. In-stream RIS is separate. */
    synchronized void reset() {
        if (!nativeReset(requireOpen()))
            throw new IllegalStateException("Cannot reset Ghostty VT; previous terminal retained");
    }

    synchronized String title() {
        return metadata(0);
    }

    /** Raw OSC 7 payload, not a decoded or trusted local path. */
    synchronized String workingDirectory() {
        return metadata(1);
    }

    private String metadata(int field) {
        byte[] bytes = nativeMetadata(requireOpen(), field);
        if (bytes == null) throw new IllegalStateException("VT metadata copy failed");
        // Decode standard UTF-8 (not JNI modified UTF-8), replacing malformed or truncated input.
        return new String(bytes, StandardCharsets.UTF_8);
    }

    synchronized int[] snapshot() {
        int[] words = nativeSnapshot(requireOpen());
        if (words == null) throw new IllegalStateException("VT snapshot failed or exceeded limit");
        return words;
    }

    synchronized byte[] drainReplies() {
        byte[] replies = nativeDrain(requireOpen());
        if (replies == null) throw new IllegalStateException("VT reply allocation failed");
        return replies;
    }

    synchronized boolean keyboardSupported() {
        return nativeKeyboardSupported(requireOpen());
    }

    /**
     * Encode one event using the VT's current modes. Returns null when the
     * encoder is unavailable or rejected the input, and an empty array when
     * the event produces no output.
     */
    synchronized byte[] encodeKey(TerminalKeyEvent event) {
        long vt = requireOpen();
        if (event == null) throw new IllegalArgumentException("event == null");
        if (!nativeKeyboardSupported(vt)) return null;
        int action;
        switch (event.action) {
            case PRESS: action = 1; break;
            case REPEAT: action = 2; break;
            case RELEASE: action = 0; break;
            default: throw new IllegalArgumentException("Unknown key action");
        }
        return nativeEncodeKey(vt, event.key.ordinal(), action, event.mods,
            event.consumedMods, event.getUtf8(), event.unshiftedCodepoint, event.composing);
    }

    @Override
    public synchronized void close() {
        if (handle != 0) {
            nativeDestroy(handle);
            handle = 0;
        }
    }

    private static native long nativeCreate(int cols, int rows, int cellWidth, int cellHeight);
    private static native boolean nativeFeed(long handle, byte[] bytes, int offset, int length);
    private static native boolean nativeResize(long handle, int cols, int rows, int cellWidth, int cellHeight);
    private static native boolean nativeReset(long handle);
    private static native byte[] nativeMetadata(long handle, int field);
    private static native int[] nativeSnapshot(long handle);
    private static native byte[] nativeDrain(long handle);
    private static native boolean nativeKeyboardSupported(long handle);
    private static native byte[] nativeEncodeKey(long handle, int key, int action, int mods,
        int consumedMods, byte[] utf8, int unshiftedCodepoint, boolean composing);
    private static native void nativeDestroy(long handle);
}
