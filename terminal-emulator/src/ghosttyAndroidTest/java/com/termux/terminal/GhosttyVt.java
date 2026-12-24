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

    /** True once per title change or RIS reset; explicit reset also counts if cleared. */
    synchronized boolean consumeTitleChanged() {
        return nativeConsumeMetadataChanged(requireOpen(), 0);
    }

    synchronized boolean consumeWorkingDirectoryChanged() {
        return nativeConsumeMetadataChanged(requireOpen(), 1);
    }

    /** Effective foreground, background, cursor, then 256 palette entries; -1 when unset. */
    synchronized int[] colors() {
        int[] colors = nativeColors(requireOpen());
        if (colors == null) throw new IllegalStateException("VT color snapshot failed");
        return colors;
    }

    /** URI at a visible cell, or null when the cell has no link or is out of bounds. */
    synchronized String hyperlink(int x, int y) {
        byte[] bytes = nativeHyperlink(requireOpen(), x, y);
        if (bytes == null || bytes.length == 0) return null;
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
    private static native boolean nativeConsumeMetadataChanged(long handle, int field);
    private static native int[] nativeColors(long handle);
    private static native byte[] nativeHyperlink(long handle, int x, int y);
    private static native int[] nativeSnapshot(long handle);
    private static native byte[] nativeDrain(long handle);
    private static native void nativeDestroy(long handle);
}
