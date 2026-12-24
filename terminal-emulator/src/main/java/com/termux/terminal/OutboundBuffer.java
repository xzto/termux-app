package com.termux.terminal;

/**
 * Bounded main-thread staging FIFO ahead of the PTY output queue. It accepts
 * slices whole or not at all and moves them to the output queue without
 * blocking, preserving FIFO order across user input and parser replies.
 */
final class OutboundBuffer {
    interface Target {
        ByteQueue.OfferResult offer(byte[] bytes, int offset, int count);
    }

    private final ByteQueue mPending;
    private final byte[] mScratch;
    private int mOffset;
    private int mLength;

    OutboundBuffer(int capacity, int scratchSize) {
        if (capacity <= 0 || scratchSize <= 0)
            throw new IllegalArgumentException("capacity and scratchSize must be positive");
        mPending = new ByteQueue(capacity);
        mScratch = new byte[scratchSize];
    }

    /** Append an entire slice, or return false without appending when closed or full. */
    synchronized boolean offer(byte[] bytes, int offset, int count) {
        return mPending.offer(bytes, offset, count) == ByteQueue.OfferResult.ACCEPTED;
    }

    synchronized int remainingCapacity() {
        return mPending.remainingCapacity();
    }

    /**
     * Move staged bytes to target until empty or full. Returns true when empty,
     * and discards staged bytes if target is closed.
     */
    synchronized boolean flush(Target target) {
        while (true) {
            if (mLength == 0) {
                int read = mPending.read(mScratch, false);
                if (read <= 0) return true;
                mOffset = 0;
                mLength = read;
            }
            ByteQueue.OfferResult result =
                target.offer(mScratch, mOffset, mLength);
            if (result == ByteQueue.OfferResult.ACCEPTED) {
                mOffset = 0;
                mLength = 0;
                continue;
            }
            if (result == ByteQueue.OfferResult.FULL) return false;
            mOffset = 0;
            mLength = 0;
            mPending.close();
            return true;
        }
    }

    synchronized void close() {
        mOffset = 0;
        mLength = 0;
        mPending.close();
    }
}
