package com.termux.terminal;

/** Bounded FIFO for all outbound bytes of a native session, consumed by its PTY writer. */
final class SessionOutputQueue implements OutboundBuffer.Target {
    private final ByteQueue mQueue;

    SessionOutputQueue(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("capacity <= 0");
        mQueue = new ByteQueue(capacity);
    }

    /**
     * Copies the entire slice in FIFO order or returns FULL or CLOSED without appending bytes.
     * Never waits for space. A slice larger than capacity always returns FULL while open.
     */
    @Override public ByteQueue.OfferResult offer(byte[] bytes, int offset, int count) {
        return mQueue.offer(bytes, offset, count);
    }

    /** Returns the byte count, 0 for a non-blocking empty read, or -1 after close discards unread bytes. */
    int read(byte[] buffer, boolean block) {
        return mQueue.read(buffer, block);
    }

    void close() {
        mQueue.close();
    }
}
