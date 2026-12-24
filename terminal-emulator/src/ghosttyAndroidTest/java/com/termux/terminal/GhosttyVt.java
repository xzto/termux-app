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

    static final int STATE_COLUMNS = 0;
    static final int STATE_ROWS = 1;
    static final int STATE_HISTORY_ROWS = 2;
    static final int STATE_VIEWPORT_TOP_ROW = 3;
    static final int STATE_CURSOR_COL = 4;
    static final int STATE_CURSOR_ROW = 5;
    static final int STATE_CURSOR_STYLE = 6;
    static final int STATE_SCROLL_COUNTER = 7;
    static final int STATE_FOREGROUND = 8;
    static final int STATE_BACKGROUND = 9;
    static final int STATE_CURSOR_COLOR = 10;
    static final int STATE_FLAGS = 11;
    static final int STATE_WORD_COUNT = 12;

    static final int STATE_CURSOR_VISIBLE = 1 << 0;
    static final int STATE_ALTERNATE_SCREEN = 1 << 1;
    static final int STATE_REVERSE_VIDEO = 1 << 2;
    static final int STATE_MOUSE_TRACKING = 1 << 3;
    static final int STATE_CURSOR_KEYS_APP = 1 << 4;
    static final int STATE_KEYPAD_APP = 1 << 5;
    static final int STATE_BRACKETED_PASTE = 1 << 6;
    static final int STATE_CURSOR_BLINKING = 1 << 7;
    static final int STATE_VIEWPORT_ACTIVE = 1 << 8;
    static final int STATE_FOREGROUND_SET = 1 << 9;
    static final int STATE_BACKGROUND_SET = 1 << 10;
    static final int STATE_CURSOR_COLOR_SET = 1 << 11;

    static final int EVENT_BELL = 1 << 0;
    static final int EVENT_COLORS = 1 << 1;
    static final int EVENT_CURSOR = 1 << 2;

    static final int COLOR_FOREGROUND = 0;
    static final int COLOR_BACKGROUND = 1;
    static final int COLOR_CURSOR = 2;

    static final int PALETTE_SIZE = 256;
    static final int ROW_HEADER = 6;
    static final int ROW_CELL = 5;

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

    synchronized int[] state() {
        int[] words = nativeState(requireOpen());
        if (words == null || words.length != STATE_WORD_COUNT)
            throw new IllegalStateException("VT state copy failed");
        return words;
    }

    synchronized int[] copyRow(int externalRow) {
        int[] words = nativeCopyRow(requireOpen(), externalRow);
        if (words == null)
            throw new IllegalStateException("VT row copy failed or row out of range");
        return words;
    }

    synchronized int[] palette() {
        int[] palette = nativeCopyPalette(requireOpen());
        if (palette == null || palette.length != PALETTE_SIZE)
            throw new IllegalStateException("VT palette copy failed");
        return palette;
    }

    synchronized void setPalette(int[] palette) {
        requireOpen();
        if (palette == null || palette.length != PALETTE_SIZE)
            throw new IllegalArgumentException("Palette must have 256 entries");
        if (!nativeSetPalette(handle, palette))
            throw new IllegalStateException("VT palette update failed");
    }

    synchronized void resetPalette() {
        if (!nativeResetPalette(requireOpen()))
            throw new IllegalStateException("VT palette reset failed");
    }

    synchronized void setColor(int slot, int argb) {
        if (slot < COLOR_FOREGROUND || slot > COLOR_CURSOR)
            throw new IllegalArgumentException("Invalid color slot");
        if (!nativeSetColor(requireOpen(), slot, argb))
            throw new IllegalStateException("VT color update failed");
    }

    synchronized void resetColor(int slot) {
        if (slot < COLOR_FOREGROUND || slot > COLOR_CURSOR)
            throw new IllegalArgumentException("Invalid color slot");
        if (!nativeResetColor(requireOpen(), slot))
            throw new IllegalStateException("VT color reset failed");
    }

    synchronized void scrollViewport(int deltaRows) {
        if (!nativeScrollViewport(requireOpen(), deltaRows))
            throw new IllegalStateException("VT viewport scroll failed");
    }

    synchronized void setViewportRow(int row) {
        if (row < 0) throw new IllegalArgumentException("Viewport row must be non-negative");
        if (!nativeSetViewportRow(requireOpen(), row))
            throw new IllegalStateException("VT viewport row update failed");
    }

    synchronized void clearScrollCounter() {
        nativeClearScrollCounter(requireOpen());
    }

    synchronized int takeEvents() {
        return nativeTakeEvents(requireOpen());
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
    private static native boolean nativeConsumeMetadataChanged(long handle, int field);
    private static native int[] nativeColors(long handle);
    private static native byte[] nativeHyperlink(long handle, int x, int y);
    private static native int[] nativeSnapshot(long handle);
    private static native byte[] nativeDrain(long handle);
    private static native int[] nativeState(long handle);
    private static native int[] nativeCopyRow(long handle, int externalRow);
    private static native int[] nativeCopyPalette(long handle);
    private static native boolean nativeSetPalette(long handle, int[] palette);
    private static native boolean nativeResetPalette(long handle);
    private static native boolean nativeSetColor(long handle, int slot, int argb);
    private static native boolean nativeResetColor(long handle, int slot);
    private static native boolean nativeScrollViewport(long handle, int deltaRows);
    private static native boolean nativeSetViewportRow(long handle, int row);
    private static native void nativeClearScrollCounter(long handle);
    private static native int nativeTakeEvents(long handle);
    private static native boolean nativeKeyboardSupported(long handle);
    private static native byte[] nativeEncodeKey(long handle, int key, int action, int mods,
        int consumedMods, byte[] utf8, int unshiftedCodepoint, boolean composing);
    private static native void nativeDestroy(long handle);
}
