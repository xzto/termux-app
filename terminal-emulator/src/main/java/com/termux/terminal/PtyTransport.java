package com.termux.terminal;

import android.annotation.SuppressLint;
import android.os.Build;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;

import java.io.FileDescriptor;
import java.io.InterruptedIOException;
import java.lang.reflect.Field;
import java.util.concurrent.TimeUnit;

/**
 * Non-blocking PTY I/O for opt-in native sessions. The single IO worker owns
 * master/wake descriptor closure; main and waiter threads only signal the wake pipe.
 */
@SuppressLint("NewApi") // Experimental path only; constructor rejects API < 23.
final class PtyTransport implements SessionTransport {

    interface Listener {
        void onInputAvailable();
        void onProcessReaped();
        void onProcessExited(int status);
        default void onOutboundAvailable() { }
    }

    // shortcut: descendants holding the slave open are cut off at this deadline; upgrade if longer drain is required.
    private static final long DRAIN_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(2);
    private static final long JOIN_TIMEOUT_MILLIS = TimeUnit.SECONDS.toMillis(5);
    private static final byte[] WAKE_BYTE = {1};

    private final int mPid;
    private final ByteQueue mInbound;
    private final SessionOutputQueue mOutbound;
    private final Listener mListener;
    private final Object mLock = new Object();

    private FileDescriptor mMasterFd;
    private int mMasterInt = -1;
    private FileDescriptor mWakeReadFd;
    private FileDescriptor mWakeWriteFd;
    private boolean mStarted;
    private boolean mCloseRequested;
    private boolean mClosed;
    private boolean mWriteStopped;
    private volatile boolean mExited;
    private int mExitStatus;
    private volatile long mDrainDeadlineNanos;

    private volatile Thread mIoThread;

    PtyTransport(int masterFd, int pid, ByteQueue inbound, SessionOutputQueue outbound, Listener listener) {
        if (masterFd < 0) throw new IllegalArgumentException("masterFd < 0");
        mPid = pid;
        mInbound = inbound;
        mOutbound = outbound;
        mListener = listener;

        FileDescriptor master = null;
        FileDescriptor wakeRead = null;
        FileDescriptor wakeWrite = null;
        boolean success = false;
        try {
            if (inbound == null || outbound == null || listener == null) {
                throw new NullPointerException("inbound, outbound and listener are required");
            }
            master = wrapFileDescriptor(masterFd);
            // shortcut: poll/StructPollfd requires API 23; upgrade with a pre-23 poller if ever selected there.
            if (Build.VERSION.SDK_INT < 23) {
                throw new UnsupportedOperationException("PtyTransport requires API 23");
            }
            setNonBlocking(masterFd);
            FileDescriptor[] wake = Os.pipe();
            wakeRead = wake[0];
            wakeWrite = wake[1];
            setNonBlocking(fileDescriptorInt(wakeRead));
            setNonBlocking(fileDescriptorInt(wakeWrite));
            synchronized (mLock) {
                mMasterFd = master;
                mMasterInt = masterFd;
                mWakeReadFd = wakeRead;
                mWakeWriteFd = wakeWrite;
            }
            success = true;
        } catch (ErrnoException e) {
            throw new IllegalStateException("Cannot initialize PTY transport", e);
        } finally {
            if (!success) {
                closeQuietly(wakeRead);
                closeQuietly(wakeWrite);
                if (master != null) {
                    closeQuietly(master);
                } else {
                    closeRawQuietly(masterFd);
                }
                if (outbound != null) outbound.close();
            }
        }
    }

    @Override public void start() {
        Thread ioThread;
        Thread waiterThread;
        synchronized (mLock) {
            if (mStarted) return;
            if (mClosed || mCloseRequested) throw new IllegalStateException("Transport is closed");
            ioThread = new Thread(this::runIo, "TermSessionIO[pid=" + mPid + "]");
            waiterThread = new Thread(this::runWaiter, "TermSessionWaiter[pid=" + mPid + "]");
            mIoThread = ioThread;
            mStarted = true;
        }
        try {
            ioThread.start();
        } catch (RuntimeException | Error failure) {
            synchronized (mLock) {
                mStarted = false;
                mIoThread = null;
            }
            throw failure;
        }
        try {
            waiterThread.start();
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    @Override public ByteQueue.OfferResult offer(byte[] bytes, int offset, int count) {
        synchronized (mLock) {
            if (mClosed || mCloseRequested || mExited || mWriteStopped) {
                return ByteQueue.OfferResult.CLOSED;
            }
            ByteQueue.OfferResult result = mOutbound.offer(bytes, offset, count);
            if (result == ByteQueue.OfferResult.ACCEPTED && count > 0) signalWakeLocked();
            return result;
        }
    }

    @Override public boolean resize(int rows, int cols, int cellWidth, int cellHeight) {
        synchronized (mLock) {
            if (mClosed || mMasterInt < 0) return false;
            JNI.setPtyWindowSize(mMasterInt, rows, cols, cellWidth, cellHeight);
            return true;
        }
    }

    @Override public void onInboundConsumed() {
        synchronized (mLock) {
            if (!mClosed && !mCloseRequested) signalWakeLocked();
        }
    }

    /** Requests closure; a started IO worker performs the actual close without waiting. */
    @Override public void close() {
        synchronized (mLock) {
            if (mClosed) return;
            if (!mStarted) {
                mCloseRequested = true;
                closeFdsAndQueuesLocked();
                return;
            }
            if (!mCloseRequested) {
                mCloseRequested = true;
                signalWakeLocked();
            }
        }
    }

    private void runWaiter() {
        int status = JNI.waitFor(mPid);
        mListener.onProcessReaped();
        beginDrain(status);
        Thread ioThread = mIoThread;
        if (ioThread != null) {
            try {
                ioThread.join(JOIN_TIMEOUT_MILLIS);
            } catch (InterruptedException ignored) {
                // The worker has a bounded drain deadline and will still close.
            }
        }
        mListener.onProcessExited(status);
    }

    private void beginDrain(int exitStatus) {
        synchronized (mLock) {
            if (mClosed) return;
            if (!mExited) {
                mDrainDeadlineNanos = System.nanoTime() + DRAIN_TIMEOUT_NANOS;
                mExitStatus = exitStatus;
                mExited = true;
            }
            signalWakeLocked();
        }
    }

    private void runIo() {
        try {
            runIoLoop();
        } finally {
            synchronized (mLock) {
                closeFdsAndQueuesLocked();
            }
        }
    }

    private void runIoLoop() {
        final byte[] readBuffer = new byte[4096];
        final byte[] writeBuffer = new byte[4096];
        byte[] pendingInbound = null;
        int writeOffset = 0;
        int writeLength = 0;
        boolean inputEof = false;
        boolean writeStopped = false;

        while (true) {
            final FileDescriptor master;
            final FileDescriptor wakeRead;
            synchronized (mLock) {
                if (mClosed) return;
                drainWakeLocked();
                if (mCloseRequested) return;
                if (mExited) {
                    if (mDrainDeadlineNanos - System.nanoTime() <= 0) return;
                    writeOffset = 0;
                    writeLength = 0;
                    writeStopped = true;
                }
                master = mMasterFd;
                wakeRead = mWakeReadFd;
            }

            if (pendingInbound != null) {
                ByteQueue.OfferResult result = mInbound.offer(pendingInbound, 0, pendingInbound.length);
                if (result == ByteQueue.OfferResult.ACCEPTED) {
                    pendingInbound = null;
                    mListener.onInputAvailable();
                } else if (result == ByteQueue.OfferResult.CLOSED) {
                    pendingInbound = null;
                    inputEof = true;
                }
            }

            if (pendingInbound == null && !inputEof) {
                while (true) {
                    if (mExited && System.nanoTime() >= mDrainDeadlineNanos) break;
                    int read;
                    try {
                        read = readMaster(master, readBuffer);
                    } catch (ErrnoException e) {
                        if (e.errno == OsConstants.EAGAIN || e.errno == OsConstants.EINTR) break;
                        inputEof = true;
                        break;
                    }
                    if (read <= 0) {
                        inputEof = true;
                        break;
                    }
                    byte[] chunk = new byte[read];
                    System.arraycopy(readBuffer, 0, chunk, 0, read);
                    ByteQueue.OfferResult result = mInbound.offer(chunk, 0, read);
                    if (result == ByteQueue.OfferResult.ACCEPTED) {
                        mListener.onInputAvailable();
                    } else if (result == ByteQueue.OfferResult.FULL) {
                        pendingInbound = chunk;
                        break;
                    } else {
                        inputEof = true;
                        break;
                    }
                }
            }

            if (!mExited && !writeStopped) {
                while (true) {
                    if (mExited) {
                        writeOffset = 0;
                        writeLength = 0;
                        break;
                    }
                    if (writeOffset == writeLength) {
                        writeOffset = 0;
                        writeLength = mOutbound.read(writeBuffer, false);
                        if (writeLength <= 0) {
                            writeLength = 0;
                            break;
                        }
                        mListener.onOutboundAvailable();
                    }
                    int written;
                    try {
                        written = writeMaster(master, writeBuffer, writeOffset, writeLength - writeOffset);
                    } catch (ErrnoException e) {
                        if (e.errno == OsConstants.EAGAIN || e.errno == OsConstants.EINTR) break;
                        writeStopped = true;
                        markWriteStopped();
                        writeOffset = 0;
                        writeLength = 0;
                        break;
                    }
                    if (written <= 0) break;
                    writeOffset += written;
                    if (writeOffset == writeLength) {
                        writeOffset = 0;
                        writeLength = 0;
                    }
                }
            }

            if (inputEof && pendingInbound == null) return;

            int pollTimeoutMillis;
            if (mExited) {
                long remainingNanos = mDrainDeadlineNanos - System.nanoTime();
                if (remainingNanos <= 0) continue;
                pollTimeoutMillis = (int) Math.min(Integer.MAX_VALUE, (remainingNanos + 999_999L) / 1_000_000L);
            } else {
                pollTimeoutMillis = -1;
            }

            StructPollfd wakePoll = new StructPollfd();
            wakePoll.fd = wakeRead;
            wakePoll.events = (short) OsConstants.POLLIN;
            boolean wantRead = pendingInbound == null && !inputEof;
            boolean wantWrite = !mExited && !writeStopped && writeOffset < writeLength;
            StructPollfd[] pollFds;
            if (wantRead || wantWrite) {
                StructPollfd masterPoll = new StructPollfd();
                masterPoll.fd = master;
                masterPoll.events = (short) ((wantRead ? OsConstants.POLLIN : 0) | (wantWrite ? OsConstants.POLLOUT : 0));
                pollFds = new StructPollfd[]{wakePoll, masterPoll};
            } else {
                pollFds = new StructPollfd[]{wakePoll};
            }
            try {
                Os.poll(pollFds, pollTimeoutMillis);
            } catch (ErrnoException e) {
                if (e.errno == OsConstants.EINTR) continue;
                return;
            }
        }
    }

    private void markWriteStopped() {
        synchronized (mLock) {
            mWriteStopped = true;
        }
    }

    private void closeFdsAndQueuesLocked() {
        if (mClosed) return;
        mClosed = true;
        FileDescriptor master = mMasterFd;
        FileDescriptor wakeRead = mWakeReadFd;
        FileDescriptor wakeWrite = mWakeWriteFd;
        mMasterFd = null;
        mMasterInt = -1;
        mWakeReadFd = null;
        mWakeWriteFd = null;
        closeQuietly(master);
        closeQuietly(wakeRead);
        closeQuietly(wakeWrite);
        if (mOutbound != null) mOutbound.close();
    }

    private void signalWakeLocked() {
        if (mWakeWriteFd == null) return;
        try {
            Os.write(mWakeWriteFd, WAKE_BYTE, 0, WAKE_BYTE.length);
        } catch (ErrnoException | InterruptedIOException ignored) {
            // Pipe full (already wakeable) or closed (worker is exiting).
        }
    }

    private void drainWakeLocked() {
        if (mWakeReadFd == null) return;
        byte[] sink = new byte[32];
        while (true) {
            try {
                int read = Os.read(mWakeReadFd, sink, 0, sink.length);
                if (read <= 0) return;
            } catch (ErrnoException e) {
                if (e.errno == OsConstants.EINTR) continue;
                return;
            } catch (InterruptedIOException ignored) {
                return;
            }
        }
    }

    private static int readMaster(FileDescriptor master, byte[] buffer) throws ErrnoException {
        try {
            return Os.read(master, buffer, 0, buffer.length);
        } catch (InterruptedIOException e) {
            throw new ErrnoException("read", OsConstants.EINTR, e);
        }
    }

    private static int writeMaster(FileDescriptor master, byte[] buffer, int offset, int count) throws ErrnoException {
        try {
            return Os.write(master, buffer, offset, count);
        } catch (InterruptedIOException e) {
            throw new ErrnoException("write", OsConstants.EINTR, e);
        }
    }

    private static void setNonBlocking(int fd) throws ErrnoException {
        // Os.fcntlInt is API 30+, while the opt-in backend supports API 29.
        int errno = JNI.setNonBlocking(fd);
        if (errno != 0) throw new ErrnoException("fcntl", errno);
    }

    private static void closeQuietly(FileDescriptor fd) {
        if (fd == null) return;
        try {
            Os.close(fd);
        } catch (ErrnoException ignored) {
            // Already closed or invalid.
        }
    }

    private static void closeRawQuietly(int fd) {
        try {
            JNI.close(fd);
        } catch (RuntimeException | Error ignored) {
            // Only reached when wrapping the descriptor already failed.
        }
    }

    private static FileDescriptor wrapFileDescriptor(int fileDescriptor) {
        FileDescriptor result = new FileDescriptor();
        try {
            Field descriptorField = fileDescriptorField();
            descriptorField.setAccessible(true);
            descriptorField.setInt(result, fileDescriptor);
            return result;
        } catch (NoSuchFieldException | IllegalAccessException | IllegalArgumentException e) {
            throw new IllegalStateException("Cannot wrap file descriptor " + fileDescriptor, e);
        }
    }

    private static int fileDescriptorInt(FileDescriptor fileDescriptor) {
        try {
            Field descriptorField = fileDescriptorField();
            descriptorField.setAccessible(true);
            return descriptorField.getInt(fileDescriptor);
        } catch (NoSuchFieldException | IllegalAccessException | IllegalArgumentException e) {
            throw new IllegalStateException("Cannot read file descriptor", e);
        }
    }

    private static Field fileDescriptorField() throws NoSuchFieldException {
        try {
            return FileDescriptor.class.getDeclaredField("descriptor");
        } catch (NoSuchFieldException e) {
            return FileDescriptor.class.getDeclaredField("fd");
        }
    }
}
