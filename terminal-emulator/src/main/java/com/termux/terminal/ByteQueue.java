package com.termux.terminal;

/** A synchronized circular byte buffer. */
final class ByteQueue {

    enum OfferResult { ACCEPTED, FULL, CLOSED }

    private final byte[] mBuffer;
    private int mHead;
    private int mStoredBytes;
    private boolean mOpen = true;

    public ByteQueue(int size) {
        mBuffer = new byte[size];
    }

    public synchronized void close() {
        mOpen = false;
        notifyAll();
    }

    public synchronized int read(byte[] buffer, boolean block) {
        while (mStoredBytes == 0 && mOpen) {
            if (block) {
                try {
                    wait();
                } catch (InterruptedException e) {
                    // Ignore.
                }
            } else {
                return 0;
            }
        }
        if (!mOpen) return -1;

        int totalRead = 0;
        int bufferLength = mBuffer.length;
        boolean wasFull = bufferLength == mStoredBytes;
        int length = buffer.length;
        int offset = 0;
        while (length > 0 && mStoredBytes > 0) {
            int oneRun = Math.min(bufferLength - mHead, mStoredBytes);
            int bytesToCopy = Math.min(length, oneRun);
            System.arraycopy(mBuffer, mHead, buffer, offset, bytesToCopy);
            mHead += bytesToCopy;
            if (mHead >= bufferLength) mHead = 0;
            mStoredBytes -= bytesToCopy;
            length -= bytesToCopy;
            offset += bytesToCopy;
            totalRead += bytesToCopy;
        }
        if (wasFull) notifyAll();
        return totalRead;
    }

    boolean tryWrite(byte[] bytes) {
        return offer(bytes, 0, bytes.length) == OfferResult.ACCEPTED;
    }

    /** Free bytes available for a non-blocking offer while open. */
    synchronized int remainingCapacity() {
        return mOpen ? mBuffer.length - mStoredBytes : 0;
    }

    /** Copy an entire slice without waiting for space, or leave the queue unchanged. */
    synchronized OfferResult offer(byte[] bytes, int offset, int count) {
        if (offset < 0 || count < 0 || offset > bytes.length - count) {
            throw new IndexOutOfBoundsException("Invalid byte slice");
        }
        if (!mOpen) return OfferResult.CLOSED;
        if (count > mBuffer.length - mStoredBytes) return OfferResult.FULL;
        if (count > 0) appendLocked(bytes, offset, count);
        return OfferResult.ACCEPTED;
    }

    /**
     * Stream the entire slice, waiting for space as needed. Unlike offer, a blocking write
     * can release the monitor between chunks. Returns false if closed before completion.
     */
    public boolean write(byte[] buffer, int offset, int lengthToWrite) {
        if (lengthToWrite <= 0) {
            throw new IllegalArgumentException("length <= 0");
        }
        if (offset < 0 || offset > buffer.length - lengthToWrite) {
            throw new IllegalArgumentException("Invalid byte slice");
        }

        final int bufferLength = mBuffer.length;

        synchronized (this) {
            while (lengthToWrite > 0) {
                while (bufferLength == mStoredBytes && mOpen) {
                    try {
                        wait();
                    } catch (InterruptedException e) {
                        // Ignore.
                    }
                }
                if (!mOpen) return false;
                int count = Math.min(lengthToWrite, bufferLength - mStoredBytes);
                appendLocked(buffer, offset, count);
                offset += count;
                lengthToWrite -= count;
            }
        }
        return true;
    }

    /** Caller holds the monitor and has checked that the non-empty slice fits. */
    private void appendLocked(byte[] bytes, int offset, int count) {
        int toEnd = mBuffer.length - mHead;
        int tail = mStoredBytes >= toEnd ? mStoredBytes - toEnd : mHead + mStoredBytes;
        int first = Math.min(count, mBuffer.length - tail);
        System.arraycopy(bytes, offset, mBuffer, tail, first);
        if (first < count) {
            System.arraycopy(bytes, offset + first, mBuffer, 0, count - first);
        }
        boolean wasEmpty = mStoredBytes == 0;
        mStoredBytes += count;
        if (wasEmpty) notifyAll();
    }
}
