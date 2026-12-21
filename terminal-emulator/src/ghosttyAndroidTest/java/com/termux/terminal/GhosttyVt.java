package com.termux.terminal;

/** Test-only owner. A handle must never escape the lock protecting close(). */
final class GhosttyVt implements AutoCloseable {
    static {
        System.loadLibrary("termux-ghostty");
    }

    private long handle;

    GhosttyVt(int cols, int rows) {
        checkSize(cols, rows);
        handle = nativeCreate(cols, rows);
        if (handle == 0) throw new IllegalStateException("Cannot create Ghostty VT");
    }

    private static void checkSize(int cols, int rows) {
        if (cols < 1 || cols > 512 || rows < 1 || rows > 512)
            throw new IllegalArgumentException("Grid dimensions must be 1..512");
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
            throw new IllegalStateException("VT reply buffer overflow");
    }

    synchronized void resize(int cols, int rows) {
        long vt = requireOpen();
        checkSize(cols, rows);
        if (!nativeResize(vt, cols, rows)) throw new IllegalStateException("VT resize failed");
    }

    synchronized int[] snapshot() {
        int[] words = nativeSnapshot(requireOpen());
        if (words == null) throw new IllegalStateException("VT snapshot failed or exceeded limit");
        return words;
    }

    synchronized byte[] drainReplies() {
        return nativeDrain(requireOpen());
    }

    @Override
    public synchronized void close() {
        if (handle != 0) {
            nativeDestroy(handle);
            handle = 0;
        }
    }

    private static native long nativeCreate(int cols, int rows);
    private static native boolean nativeFeed(long handle, byte[] bytes, int offset, int length);
    private static native boolean nativeResize(long handle, int cols, int rows);
    private static native int[] nativeSnapshot(long handle);
    private static native byte[] nativeDrain(long handle);
    private static native void nativeDestroy(long handle);
}
