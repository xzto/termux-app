package com.termux.terminal;

import android.annotation.SuppressLint;
import android.os.Handler;
import android.os.Message;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A terminal session, consisting of a process coupled to a terminal interface.
 * <p>
 * The subprocess will be executed by the constructor, and when the size is made known by a call to
 * {@link #updateSize(int, int, int, int)} terminal emulation will begin and threads will be spawned to handle the subprocess I/O.
 * All terminal emulation and callback methods will be performed on the main thread.
 * <p>
 * The child process may be exited forcefully by using the {@link #finishIfRunning()} method.
 * <p>
 * NOTE: The terminal session may outlive the EmulatorView, so be careful with callbacks!
 */
public final class TerminalSession extends TerminalOutput {

    private static final int MSG_NEW_INPUT = 1;
    private static final int MSG_RESUME = 2;
    private static final int MSG_PROCESS_EXITED = 4;
    private static final byte[] EMPTY_KEY_TEXT = new byte[0];
    private static final int NATIVE_FEED_CHUNK = 4096;
    static final int OUTBOUND_STAGE_LIMIT = 64 * 1024;
    private static final int OUTBOUND_SCRATCH_LIMIT = 4096;
    /** Matches the 1..512 per-axis grid limit enforced by GhosttyVt and SessionFrame. */
    private static final int MAX_RESIZE_DIMENSION = 512;

    /** Outbound slice sink; package-private so JVM tests can capture writes without a PTY. */
    interface OutboundSink {
        ByteQueue.OfferResult offer(byte[] data, int offset, int count);
    }

    public final String mHandle = UUID.randomUUID().toString();

    TerminalEmulator mEmulator;

    private final SessionBackendFactory mBackendFactory;
    /** Whether the default blocking Java transport was selected once in the constructor. */
    private final boolean mLegacyJava;
    private SessionBackend mBackend;
    /** Only created for injected factories; the default Java path never loads the experimental transport. */
    private SessionTransport mTransport;
    OutboundSink mOutboundSink;
    boolean mBackendClosed;
    private boolean mProcessExitHandled;
    private boolean mReaped;
    private String mLastTitle;
    private String mCurrentWorkingDirectory;
    private TerminalProgress mProgress = TerminalProgress.NONE;
    private boolean mRenderHeld;
    private TerminalSemanticPrompt.State mSemanticPromptState = TerminalSemanticPrompt.State.NONE;
    private TerminalSemanticPrompt mLastSemanticPrompt;
    private List<TerminalProgramStatus> mProgramStatus = Collections.emptyList();
    private String mTerminfoName;
    private String mXtversionIdentity;
    private int mDefaultCursorStyle = TerminalEmulator.DEFAULT_TERMINAL_CURSOR_STYLE;
    private boolean mDefaultCursorBlink;
    private boolean mCursorDefaultsKnown;
    private final TerminalProtocolPolicy mProtocolPolicy = new TerminalProtocolPolicy();
    private final Thread mMainThread = Thread.currentThread();
    private boolean mNotificationPosted;
    private boolean mWindowFocused;
    private boolean mColorSchemeKnown;
    private boolean mDarkColorScheme;
    private boolean mTerminalColorsKnown;
    private final int[] mTerminalColors = new int[TextStyle.NUM_INDEXED_COLORS];
    private boolean mResizeWindowEnabled;
    private boolean mApplyingResizeRequest;
    private int mColumns;
    private int mRows;
    private int mCellWidthPixels;
    private int mCellHeightPixels;

    /**
     * A queue written to from a separate thread when the process outputs, and read by main thread to process by
     * terminal emulator.
     */
    final ByteQueue mProcessToTerminalIOQueue = new ByteQueue(64 * 1024);
    /** Whether a {@link #MSG_NEW_INPUT} wakeup is already queued for the main thread. */
    private final AtomicBoolean mNewInputMessagePending = new AtomicBoolean();
    /** Whether a {@link #MSG_RESUME} wakeup is already queued for the main thread. */
    private final AtomicBoolean mResumeMessagePending = new AtomicBoolean();
    /** Staging FIFO for native-session user input and parser replies. */
    private final OutboundBuffer mOutboundBuffer =
        new OutboundBuffer(OUTBOUND_STAGE_LIMIT, OUTBOUND_SCRATCH_LIMIT);
    /** Remaining bytes of a partially consumed native feed chunk. */
    private int mInboundOffset;
    private int mInboundLength;
    /**
     * A queue written to from the main thread due to user interaction, and read by another thread which forwards by
     * writing to the {@link #mTerminalFileDescriptor}.
     */
    final ByteQueue mTerminalToProcessIOQueue = new ByteQueue(4096);
    /** Buffer to write translate code points into utf8 before writing to mTerminalToProcessIOQueue */
    private final byte[] mUtf8InputBuffer = new byte[5];
    /** Main-thread buffer for draining {@link #mProcessToTerminalIOQueue}. */
    private final byte[] mReceiveBuffer = new byte[64 * 1024];

    /** Callback which gets notified when a session finishes or changes title. */
    TerminalSessionClient mClient;

    /** The pid of the shell process. 0 if not started and -1 if finished running. */
    int mShellPid;

    /** The exit status of the shell process. Only valid if ${@link #mShellPid} is -1. */
    int mShellExitStatus;

    /**
     * The file descriptor referencing the master half of a pseudo-terminal pair, resulting from calling
     * {@link JNI#createSubprocess(String, String, String[], String[], int[], int, int, int, int)}.
     */
    private int mTerminalFileDescriptor = -1;

    /** Set by the application for user identification of session, not by terminal. */
    public String mSessionName;

    final Handler mMainThreadHandler = new MainThreadHandler();

    private final String mShellPath;
    private final String mCwd;
    private final String[] mArgs;
    private final String[] mEnv;
    private final Integer mTranscriptRows;


    private static final String LOG_TAG = "TerminalSession";

    public TerminalSession(String shellPath, String cwd, String[] args, String[] env, Integer transcriptRows, TerminalSessionClient client) {
        this(shellPath, cwd, args, env, transcriptRows, client, SessionBackendFactory.JAVA);
    }

    /**
     * Create a session with an explicit backend factory. Adapters and tests that need the
     * opt-in native backend pass its factory here; every other caller should use the
     * default constructor, which selects {@link SessionBackendFactory#JAVA}.
     */
    public TerminalSession(String shellPath, String cwd, String[] args, String[] env, Integer transcriptRows,
                           TerminalSessionClient client, SessionBackendFactory backendFactory) {
        this.mShellPath = shellPath;
        this.mCwd = cwd;
        this.mArgs = args;
        this.mEnv = env;
        this.mTranscriptRows = transcriptRows;
        this.mClient = client;
        this.mBackendFactory = Objects.requireNonNull(backendFactory, "backendFactory");
        this.mLegacyJava = this.mBackendFactory == SessionBackendFactory.JAVA;
    }

    /**
     * @param client The {@link TerminalSessionClient} interface implementation to allow
     *               for communication between {@link TerminalSession} and its client.
     */
    public void updateTerminalSessionClient(TerminalSessionClient client) {
        mClient = client;

        if (mBackend != null) {
            if (mLegacyJava) {
                mBackend.updateTerminalSessionClient(client);
            } else {
                mutateBackend(() -> mBackend.updateTerminalSessionClient(client));
            }
        }
    }

    /** Inform the attached pty of the new size and reflow or initialize the emulator. */
    public void updateSize(int columns, int rows, int cellWidthPixels, int cellHeightPixels) {
        if (!mLegacyJava) validateSize(columns, rows, cellWidthPixels, cellHeightPixels);
        if (mBackend == null) {
            initializeEmulator(columns, rows, cellWidthPixels, cellHeightPixels);
        } else if (mLegacyJava) {
            resizeLegacyPty(rows, columns, cellWidthPixels, cellHeightPixels);
            mBackend.resize(columns, rows, cellWidthPixels, cellHeightPixels);
            recordSize(columns, rows, cellWidthPixels, cellHeightPixels);
        } else {
            int oldColumns = mColumns;
            int oldRows = mRows;
            int oldCellWidth = mCellWidthPixels;
            int oldCellHeight = mCellHeightPixels;
            recordSize(columns, rows, cellWidthPixels, cellHeightPixels);
            try {
                // Backend first: transport is only moved after the backend accepts the size.
                mutateBackend(() -> mBackend.resize(columns, rows, cellWidthPixels, cellHeightPixels));
            } catch (RuntimeException | Error failure) {
                resyncSizeAfterFailure(oldColumns, oldRows, oldCellWidth, oldCellHeight,
                    columns, rows, cellWidthPixels, cellHeightPixels);
                throw failure;
            }
            if (mTransport != null) mTransport.resize(rows, columns, cellWidthPixels, cellHeightPixels);
        }
    }

    private static void validateSize(int columns, int rows, int cellWidthPixels, int cellHeightPixels) {
        if (columns < 1 || columns > MAX_RESIZE_DIMENSION || rows < 1 || rows > MAX_RESIZE_DIMENSION)
            throw new IllegalArgumentException("Grid dimensions must be 1.." + MAX_RESIZE_DIMENSION);
        if (cellWidthPixels < 1 || cellHeightPixels < 1 ||
            cellWidthPixels > Integer.MAX_VALUE / columns || cellHeightPixels > Integer.MAX_VALUE / rows)
            throw new IllegalArgumentException("Invalid cell pixel dimensions");
    }

    private void resyncSizeAfterFailure(int oldColumns, int oldRows, int oldCellWidth, int oldCellHeight,
                                        int requestedColumns, int requestedRows,
                                        int requestedCellWidth, int requestedCellHeight) {
        int columns = oldColumns;
        int rows = oldRows;
        int cellWidth = oldCellWidth;
        int cellHeight = oldCellHeight;
        if (mBackend != null && !mBackendClosed) {
            try {
                TerminalViewport viewport = mBackend.getViewport();
                if (viewport != null) {
                    int actualColumns = viewport.getColumns();
                    int actualRows = viewport.getRows();
                    if (actualColumns > 0 && actualRows > 0) {
                        columns = actualColumns;
                        rows = actualRows;
                        // Viewport has no cell-pixel query; only adopt requested cell
                        // dimensions when its grid proves the resize was applied.
                        if (actualColumns == requestedColumns && actualRows == requestedRows) {
                            cellWidth = requestedCellWidth;
                            cellHeight = requestedCellHeight;
                        }
                    }
                }
            } catch (RuntimeException ignored) {
                // Keep the last known size when the backend cannot report its grid.
            }
        }
        recordSize(columns, rows, cellWidth, cellHeight);
        if (mTransport != null) mTransport.resize(rows, columns, cellWidth, cellHeight);
    }

    private void recordSize(int columns, int rows, int cellWidthPixels, int cellHeightPixels) {
        mColumns = columns;
        mRows = rows;
        mCellWidthPixels = cellWidthPixels;
        mCellHeightPixels = cellHeightPixels;
    }

    /** The terminal title as set through escape sequences or null if none set. */
    public String getTitle() {
        return (mBackend == null) ? null : mBackend.getTitle();
    }

    /**
     * Set the terminal emulator's window size and start terminal emulation.
     *
     * @param columns The number of columns in the terminal window.
     * @param rows    The number of rows in the terminal window.
     */
    public void initializeEmulator(int columns, int rows, int cellWidthPixels, int cellHeightPixels) {
        SessionBackend backend = mBackendFactory.create(this, columns, rows, cellWidthPixels, cellHeightPixels, mTranscriptRows, mClient);
        mBackend = backend;
        mBackendClosed = false;
        recordSize(columns, rows, cellWidthPixels, cellHeightPixels);
        mTransport = null;
        mOutboundSink = null;
        mInboundOffset = 0;
        mInboundLength = 0;
        synchronized (this) {
            mReaped = false;
            mProcessExitHandled = false;
        }
        mProgress = TerminalProgress.NONE;
        mCurrentWorkingDirectory = null;
        mRenderHeld = false;
        mNotificationPosted = false;
        mSemanticPromptState = TerminalSemanticPrompt.State.NONE;
        mLastSemanticPrompt = null;
        mProgramStatus = Collections.emptyList();
        if (mLegacyJava) {
            mEmulator = backend.getEmulator();
        } else {
            mLastTitle = null;
            clearFocusState();
            try {
                applyInitialColorConfig(backend);
                applyResizeWindowPolicy(backend);
                applyTerminfoName(backend);
                applyXtversion(backend);
                applyCursorDefaults(backend);
            } catch (RuntimeException | Error failure) {
                closeBackendOnStartupFailure(failure);
                throw failure;
            }
        }

        int[] processId = new int[1];
        int masterFd;
        try {
            masterFd = JNI.createSubprocess(mShellPath, mCwd, mArgs, mEnv, processId, rows, columns, cellWidthPixels, cellHeightPixels);
            if (masterFd < 0) throw new IllegalStateException("createSubprocess returned " + masterFd);
        } catch (RuntimeException | Error failure) {
            closeBackendOnStartupFailure(failure);
            throw failure;
        }
        mShellPid = processId[0];

        if (mLegacyJava) {
            mTerminalFileDescriptor = masterFd;
            mClient.setTerminalShellPid(this, mShellPid);
            final FileDescriptor terminalFileDescriptorWrapped = wrapFileDescriptor(masterFd, mClient);
            final int shellPid = mShellPid;

            new Thread("TermSessionInputReader[pid=" + shellPid + "]") {
                @Override
                public void run() {
                    try (InputStream termIn = new FileInputStream(terminalFileDescriptorWrapped)) {
                        final byte[] buffer = new byte[4096];
                        while (true) {
                            int read = termIn.read(buffer);
                            if (read == -1) return;
                            if (!mProcessToTerminalIOQueue.write(buffer, 0, read)) return;

                            // Only send `MSG_NEW_INPUT` if not already sent.
                            // `compareAndSet()` will return `false` if value is already `true`.
                            if (mNewInputMessagePending.compareAndSet(false, true) &&
                                !mMainThreadHandler.sendEmptyMessage(MSG_NEW_INPUT)) {
                                // Reset if `sendEmptyMessage()` fails.
                                mNewInputMessagePending.set(false);
                            }
                        }
                    } catch (Exception e) {
                        // Ignore, just shutting down.
                    }
                }
            }.start();

            new Thread("TermSessionOutputWriter[pid=" + shellPid + "]") {
                @Override
                public void run() {
                    final byte[] buffer = new byte[4096];
                    try (FileOutputStream termOut = new FileOutputStream(terminalFileDescriptorWrapped)) {
                        while (true) {
                            int bytesToWrite = mTerminalToProcessIOQueue.read(buffer, true);
                            if (bytesToWrite == -1) return;
                            termOut.write(buffer, 0, bytesToWrite);
                        }
                    } catch (IOException e) {
                        // Ignore.
                    }
                }
            }.start();

            new Thread("TermSessionWaiter[pid=" + shellPid + "]") {
                @Override
                public void run() {
                    int processExitCode = JNI.waitFor(shellPid);
                    synchronized (TerminalSession.this) {
                        mReaped = true;
                    }
                    mMainThreadHandler.sendMessage(mMainThreadHandler.obtainMessage(MSG_PROCESS_EXITED, processExitCode));
                }
            }.start();
        } else {
            boolean transportOwnsMaster = false;
            SessionOutputQueue outbound = null;
            try {
                outbound = new SessionOutputQueue(64 * 1024);
                PtyTransport.Listener listener = new PtyTransport.Listener() {
                    @Override
                    public void onInputAvailable() {
                        if (mNewInputMessagePending.compareAndSet(false, true) &&
                            !mMainThreadHandler.sendEmptyMessage(MSG_NEW_INPUT)) {
                            mNewInputMessagePending.set(false);
                        }
                    }

                    @Override
                    public void onProcessReaped() {
                        synchronized (TerminalSession.this) {
                            mReaped = true;
                        }
                    }

                    @Override
                    public void onProcessExited(int status) {
                        mMainThreadHandler.sendMessage(mMainThreadHandler.obtainMessage(MSG_PROCESS_EXITED, status));
                    }

                    @Override
                    public void onOutboundAvailable() {
                        if (mProcessExitHandled || mBackend == null || mBackendClosed) return;
                        if (mResumeMessagePending.compareAndSet(false, true) &&
                            !mMainThreadHandler.sendEmptyMessage(MSG_RESUME)) {
                            mResumeMessagePending.set(false);
                        }
                    }
                };
                transportOwnsMaster = true;
                mTransport = new PtyTransport(masterFd, mShellPid, mProcessToTerminalIOQueue, outbound, listener);
                mOutboundSink = mTransport::offer;
                mClient.setTerminalShellPid(this, mShellPid);
                drainRepliesAndState();
                mTransport.start();
            } catch (RuntimeException | Error failure) {
                mOutboundSink = null;
                if (mTransport != null) {
                    mTransport.close();
                    mTransport = null;
                } else {
                    if (!transportOwnsMaster && masterFd >= 0) JNI.close(masterFd);
                    if (outbound != null) outbound.close();
                }
                synchronized (this) {
                    if (mShellPid > 0) {
                        mShellPid = -1;
                        mReaped = true;
                    }
                }
                closeBackendOnStartupFailure(failure);
                throw failure;
            }
        }

    }

    /** Write data to the shell process. */
    @Override
    public void write(byte[] data, int offset, int count) {
        if (mShellPid > 0) {
            if (mLegacyJava) {
                mTerminalToProcessIOQueue.write(data, offset, count);
            } else {
                // Parser replies were emitted before this user input; never let input overtake them.
                drainReplies();
                sendOutbound(data, offset, count);
            }
        }
    }

    /** Write the Unicode code point to the terminal encoded in UTF-8. */
    public void writeCodePoint(boolean prependEscape, int codePoint) {
        if (codePoint > 1114111 || (codePoint >= 0xD800 && codePoint <= 0xDFFF)) {
            // 1114111 (= 2**16 + 1024**2 - 1) is the highest code point, [0xD800,0xDFFF] is the surrogate range.
            throw new IllegalArgumentException("Invalid code point: " + codePoint);
        }

        int bufferPosition = 0;
        if (prependEscape) mUtf8InputBuffer[bufferPosition++] = 27;

        if (codePoint <= /* 7 bits */0b1111111) {
            mUtf8InputBuffer[bufferPosition++] = (byte) codePoint;
        } else if (codePoint <= /* 11 bits */0b11111111111) {
            /* 110xxxxx leading byte with leading 5 bits */
            mUtf8InputBuffer[bufferPosition++] = (byte) (0b11000000 | (codePoint >> 6));
            /* 10xxxxxx continuation byte with following 6 bits */
            mUtf8InputBuffer[bufferPosition++] = (byte) (0b10000000 | (codePoint & 0b111111));
        } else if (codePoint <= /* 16 bits */0b1111111111111111) {
            /* 1110xxxx leading byte with leading 4 bits */
            mUtf8InputBuffer[bufferPosition++] = (byte) (0b11100000 | (codePoint >> 12));
            /* 10xxxxxx continuation byte with following 6 bits */
            mUtf8InputBuffer[bufferPosition++] = (byte) (0b10000000 | ((codePoint >> 6) & 0b111111));
            /* 10xxxxxx continuation byte with following 6 bits */
            mUtf8InputBuffer[bufferPosition++] = (byte) (0b10000000 | (codePoint & 0b111111));
        } else { /* We have checked codePoint <= 1114111 above, so we have max 21 bits = 0b111111111111111111111 */
            /* 11110xxx leading byte with leading 3 bits */
            mUtf8InputBuffer[bufferPosition++] = (byte) (0b11110000 | (codePoint >> 18));
            /* 10xxxxxx continuation byte with following 6 bits */
            mUtf8InputBuffer[bufferPosition++] = (byte) (0b10000000 | ((codePoint >> 12) & 0b111111));
            /* 10xxxxxx continuation byte with following 6 bits */
            mUtf8InputBuffer[bufferPosition++] = (byte) (0b10000000 | ((codePoint >> 6) & 0b111111));
            /* 10xxxxxx continuation byte with following 6 bits */
            mUtf8InputBuffer[bufferPosition++] = (byte) (0b10000000 | (codePoint & 0b111111));
        }
        write(mUtf8InputBuffer, 0, bufferPosition);
    }

    public TerminalEmulator getEmulator() {
        return (mBackend == null) ? null : mBackend.getEmulator();
    }

    /** Latest bounded OSC 9;4 progress; cleared on reset, completion, close and removal. */
    public TerminalProgress getProgress() {
        return mProgress;
    }

    /**
     * Sanitized local directory reported by OSC 7 / OSC 1337 for non-legacy backends;
     * null when unset, invalid, reset or closed. Legacy Java/default sessions have no
     * OSC report and fall back to the OS-visible {@link #getCwd()}.
     */
    public String getCurrentWorkingDirectory() {
        return mLegacyJava ? getCwd() : mCurrentWorkingDirectory;
    }

    /** Clear only the reported OSC directory, notifying the client once if it changed. */
    public void clearCurrentWorkingDirectory() {
        if (mCurrentWorkingDirectory == null) return;
        mCurrentWorkingDirectory = null;
        if (mClient != null) mClient.onCurrentWorkingDirectoryChanged(this);
    }

    /** True while synchronized output (mode 2026) requests redraw deferral; false for Java. */
    public boolean isRenderHeld() {
        return mRenderHeld;
    }

    /** Current OSC 133 command step tracked from semantic prompt events; NONE for Java. */
    public TerminalSemanticPrompt.State getSemanticPromptState() {
        return mSemanticPromptState;
    }

    /** Latest OSC 133 event delivered on this session, or null before one or after clearing. */
    public TerminalSemanticPrompt getLastSemanticPrompt() {
        return mLastSemanticPrompt;
    }

    /** Current bounded OSC 7501 program status records; empty for Java and after clearing. */
    public List<TerminalProgramStatus> getProgramStatusRecords() {
        return mProgramStatus;
    }

    /** Clear only the session semantic prompt state, notifying the client once if needed; backend state is untouched. */
    public void clearSemanticPromptState() {
        if (mSemanticPromptState == TerminalSemanticPrompt.State.NONE && mLastSemanticPrompt == null) return;
        mSemanticPromptState = TerminalSemanticPrompt.State.NONE;
        mLastSemanticPrompt = null;
        if (mClient != null) mClient.onSemanticPromptCleared(this);
    }

    /** Clear only the session program status view, notifying the client once if needed; backend state is untouched. */
    public void clearProgramStatus() {
        if (mProgramStatus.isEmpty()) return;
        mProgramStatus = Collections.emptyList();
        if (mClient != null) mClient.onProgramStatusChanged(this, mProgramStatus);
    }

    /** Clear only the session progress view, notifying the client once if it changed; backend state is untouched. */
    public void clearProgress() {
        if (mProgress.equals(TerminalProgress.NONE)) return;
        mProgress = TerminalProgress.NONE;
        if (mClient != null) mClient.onProgressChanged(this);
    }

    /** Opt in this session to desktop notifications; off by default for remote output safety. */
    public void setNotificationsEnabled(boolean enabled) {
        mProtocolPolicy.setNotificationsEnabled(enabled);
        if (!enabled) clearNotifications();
    }

    /** Clear only the posted notification view, notifying the client once if needed. */
    public void clearNotifications() {
        if (!mNotificationPosted) return;
        mNotificationPosted = false;
        if (mClient != null) mClient.onNotificationsCleared(this);
    }

    private boolean onMainThread(String action) {
        if (Thread.currentThread() == mMainThread) return true;
        Logger.logWarn(mClient, LOG_TAG, "Ignored " + action + " off the main thread");
        return false;
    }

    /** Sets the XTGETTCAP TN terminfo name for the native backend; null or empty clears it. */
    public void setTerminfoName(String name) {
        if (!onMainThread("terminfo name update")) return;
        if (name != null && name.getBytes(StandardCharsets.UTF_8).length > 128)
            throw new IllegalArgumentException("Terminfo name exceeds 128 bytes");
        mTerminfoName = name == null || name.isEmpty() ? null : name;
        if (mBackend == null || mBackendClosed || mLegacyJava) return;
        try {
            String value = mTerminfoName;
            mutateBackend(() -> mBackend.setTerminfoName(value));
        } catch (RuntimeException failure) {
            Logger.logWarn(mClient, LOG_TAG, "Failed to update terminfo name: " + failure.getMessage());
        }
    }

    /** Sets the XTVERSION identity reply for the native backend; null clears the override. */
    public void setXtversion(String identity) {
        if (!onMainThread("XTVERSION identity update")) return;
        if (identity != null) {
            if (identity.getBytes(StandardCharsets.US_ASCII).length > 128)
                throw new IllegalArgumentException("XTVERSION identity exceeds 128 bytes");
            for (int i = 0; i < identity.length(); i++) {
                char c = identity.charAt(i);
                if (c < 0x20 || c > 0x7e)
                    throw new IllegalArgumentException("XTVERSION identity must be printable ASCII");
            }
        }
        String value = identity == null || identity.isEmpty() ? null : identity;
        if (mBackend == null || mBackendClosed || mLegacyJava) {
            mXtversionIdentity = value;
            return;
        }
        try {
            mutateBackend(() -> mBackend.setXtversion(value));
            mXtversionIdentity = value;
        } catch (RuntimeException failure) {
            Logger.logWarn(mClient, LOG_TAG, "Failed to update XTVERSION identity: " + failure.getMessage());
        }
    }

    /** Sets the DECSCUSR default cursor style and blink for the native backend. */
    public void setCursorDefaults(int style, boolean blink) {
        if (style != TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK
            && style != TerminalEmulator.TERMINAL_CURSOR_STYLE_UNDERLINE
            && style != TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR)
            throw new IllegalArgumentException("Invalid cursor style");
        if (!onMainThread("cursor defaults update")) return;
        mDefaultCursorStyle = style;
        mDefaultCursorBlink = blink;
        mCursorDefaultsKnown = true;
        if (mBackend == null || mBackendClosed || mLegacyJava) return;
        try {
            mutateBackend(() -> mBackend.setCursorDefaults(style, blink));
        } catch (RuntimeException failure) {
            Logger.logWarn(mClient, LOG_TAG, "Failed to update cursor defaults: " + failure.getMessage());
        }
    }

    /** Opt in this session to CSI 8 t resize-window requests; off by default. */
    public void setResizeWindowEnabled(boolean enabled) {
        if (!onMainThread("resize-window policy update")) return;
        mResizeWindowEnabled = enabled;
        if (mBackend == null || mBackendClosed) return;
        if (!enabled) clearPendingResizeRequests();
        if (mLegacyJava) return;
        try {
            mutateBackend(() -> mBackend.setResizeWindowEnabled(enabled));
        } catch (RuntimeException failure) {
            Logger.logWarn(mClient, LOG_TAG, "Failed to update resize-window policy: " + failure.getMessage());
        }
    }

    /** Discard any pending resize-window request without resizing the session. */
    public void clearPendingResizeRequests() {
        if (!onMainThread("resize-window request clear")) return;
        if (mBackend == null || mBackendClosed) return;
        try {
            mBackend.takeResizeRequest();
        } catch (RuntimeException failure) {
            Logger.logWarn(mClient, LOG_TAG, "Failed to clear resize-window request: " + failure.getMessage());
        }
    }

    /** Opt in this session to OSC 52 clipboard reads; off by default. */
    public void setClipboardReadsEnabled(boolean enabled) {
        mProtocolPolicy.setClipboardReadsEnabled(enabled);
    }

    /** Opt in this session to OSC 52 clipboard writes and clears; each request still needs confirmation. */
    public void setClipboardWritesEnabled(boolean enabled) {
        int pending = mProtocolPolicy.pendingClipboardRequestCount();
        mProtocolPolicy.setClipboardWritesEnabled(enabled);
        if (!enabled && pending > 0 && mClient != null)
            mClient.onClipboardRequestsCleared(this);
    }

    /** Bypass clipboard write/clear prompts after the user chose "Always allow". */
    public void setClipboardWritesAlwaysAllowed(boolean alwaysAllowed) {
        mProtocolPolicy.setClipboardWritesAlwaysAllowed(alwaysAllowed);
    }

    public void setClipboardAllowedSelections(String selections) {
        mProtocolPolicy.setClipboardAllowedSelections(selections);
    }

    /** Cancel every pending clipboard write/clear and dismiss any client prompt. */
    public void cancelPendingClipboardRequests() {
        int pending = mProtocolPolicy.pendingClipboardRequestCount();
        mProtocolPolicy.cancelAllPendingClipboardRequests();
        if (pending > 0 && mClient != null) mClient.onClipboardRequestsCleared(this);
    }

    /** Confirm a pending write/clear and deliver it to the client on the main thread. */
    public boolean confirmClipboardWrite(long pendingRequestId) {
        if (Thread.currentThread() != mMainThread) {
            Logger.logWarn(mClient, LOG_TAG, "Rejected OSC 52 clipboard confirmation off the main thread");
            mProtocolPolicy.cancelPendingClipboardWrite(pendingRequestId);
            return false;
        }
        if (mBackendClosed || mProcessExitHandled) {
            mProtocolPolicy.cancelPendingClipboardWrite(pendingRequestId);
            return false;
        }
        TerminalClipboardRequest request = mProtocolPolicy.confirmPendingClipboardWrite(pendingRequestId);
        if (request == null || mClient == null) return false;
        return performClipboardWrite(request);
    }

    private boolean performClipboardWrite(TerminalClipboardRequest request) {
        if (mClient == null) return false;
        try {
            return mClient.onClipboardWrite(this, request);
        } catch (RuntimeException e) {
            Logger.logStackTraceWithMessage(mClient, LOG_TAG, "Failed clipboard write", e);
            return false;
        }
    }

    public boolean cancelClipboardWrite(long pendingRequestId) {
        return mProtocolPolicy.cancelPendingClipboardWrite(pendingRequestId);
    }

    /**
     * Paste user clipboard text. Each backend applies its safety policy and mode
     * 2004/5522 framing; the session only validates and drains native replies.
     */
    public boolean pasteText(String text) {
        if (text == null || TerminalPaste.exceedsLimit(text) || mBackend == null
            || mBackendClosed || mProcessExitHandled || mShellPid <= 0)
            return false;
        try {
            return mBackend.pasteText(text);
        } finally {
            if (!mLegacyJava) drainRepliesAndState();
        }
    }

    /** Backend-neutral viewport; null before initialization. */
    public TerminalViewport getViewport() {
        return (mBackend == null) ? null : mBackend.getViewport();
    }

    /** Backend-neutral graphics provider; null before initialization and for Java. */
    public TerminalGraphics getGraphics() {
        return (mBackend == null) ? null : mBackend.getGraphics();
    }

    /** Whether the selected backend can encode key events into PTY input. */
    public boolean supportsKeyEncoding() {
        return mBackend != null && mBackend.supportsKeyEncoding();
    }

    /**
     * Encode one key event on the main thread and queue its complete byte slice once.
     * Returns false when unsupported, closed, or encoding failed; never falls back to legacy bytes.
     */
    public boolean sendKey(TerminalKeyEvent event) {
        if (event == null) throw new IllegalArgumentException("event == null");
        if (!supportsKeyEncoding() || mBackendClosed || mShellPid <= 0) return false;
        byte[] encoded = mBackend.encodeKey(event);
        if (encoded == null) return false;
        if (encoded.length > 0) sendOutbound(encoded, 0, encoded.length);
        return true;
    }

    /** Encode a PRESS and synthetic RELEASE tap and queue both encodings as one slice. */
    public boolean sendKeyTap(TerminalKeyEvent press) {
        if (press == null) throw new IllegalArgumentException("press == null");
        if (press.action != TerminalKeyEvent.Action.PRESS)
            throw new IllegalArgumentException("sendKeyTap requires a PRESS event");
        if (!supportsKeyEncoding() || mBackendClosed || mShellPid <= 0) return false;
        byte[] pressBytes = mBackend.encodeKey(press);
        if (pressBytes == null) return false;
        TerminalKeyEvent release = new TerminalKeyEvent(press.key, TerminalKeyEvent.Action.RELEASE,
            press.mods, press.consumedMods, EMPTY_KEY_TEXT, press.unshiftedCodepoint, press.composing);
        byte[] releaseBytes = mBackend.encodeKey(release);
        if (releaseBytes == null) return false;
        if (pressBytes.length == 0 && releaseBytes.length == 0) return true;
        byte[] combined = new byte[pressBytes.length + releaseBytes.length];
        System.arraycopy(pressBytes, 0, combined, 0, pressBytes.length);
        System.arraycopy(releaseBytes, 0, combined, pressBytes.length, releaseBytes.length);
        sendOutbound(combined, 0, combined.length);
        return true;
    }

    /** Package-private adapter access to the retained frame; null before init and for Java. */
    SessionFrame getFrame() {
        return (mBackend == null) ? null : mBackend.getFrame();
    }

    /** Notify the {@link #mClient} that the screen has changed. */
    protected void notifyScreenUpdate() {
        mClient.onTextChanged(this);
    }

    /** Reset state for terminal emulator state. */
    public void reset() {
        try {
            if (mLegacyJava) {
                mBackend.reset();
            } else {
                // Host focus state survives a terminal reset so a later focus loss still reports.
                // mutateBackend drains pending applied resize requests so the host stays in sync.
                mutateBackend(() -> mBackend.reset());
                reapplyColorConfig();
            }
        } finally {
            clearRenderHeld();
            clearProgress();
            clearSemanticPromptState();
            clearProgramStatus();
            clearCurrentWorkingDirectory();
            clearNotifications();
            cancelPendingClipboardRequests();
        }
        notifyScreenUpdate();
    }

    /**
     * Update window focus for this session. Focus reporting (mode 1004) is emitted only
     * for the host's current running session; the default Java backend ignores it.
     */
    public void setWindowFocused(boolean focused) {
        if (mWindowFocused == focused) return;
        mWindowFocused = focused;
        if (mLegacyJava || mBackend == null || mBackendClosed || mProcessExitHandled || mShellPid <= 0)
            return;
        // Backend encodes nothing when mode 1004 is off, so focus-out never needs a prior focus-in.
        byte[] encoded = mBackend.encodeFocus(focused);
        if (encoded != null && encoded.length > 0) sendProtocolReply(encoded, "focus");
    }

    /** Set the app dark/light color scheme and report mode 2031 changes to the running shell. */
    public void setColorScheme(boolean dark) {
        boolean changed = !mColorSchemeKnown || mDarkColorScheme != dark;
        mColorSchemeKnown = true;
        mDarkColorScheme = dark;
        if (!changed || mLegacyJava || mBackend == null || mBackendClosed || mProcessExitHandled)
            return;
        mutateBackend(() -> mBackend.setColorScheme(dark));
        byte[] encoded = mBackend.encodeColorScheme();
        if (encoded != null && encoded.length > 0) sendProtocolReply(encoded, "color scheme");
    }

    /**
     * Push Termux default colors: 256 palette entries followed by foreground, background
     * and cursor. The default Java backend updates its live emulator palette.
     */
    public void setTerminalColors(int[] colors) {
        if (colors == null || colors.length != TextStyle.NUM_INDEXED_COLORS)
            throw new IllegalArgumentException("colors must have " + TextStyle.NUM_INDEXED_COLORS + " entries");
        if (mTerminalColorsKnown && Arrays.equals(mTerminalColors, colors)) return;
        System.arraycopy(colors, 0, mTerminalColors, 0, TextStyle.NUM_INDEXED_COLORS);
        mTerminalColorsKnown = true;
        if (mBackend == null || mBackendClosed || (!mLegacyJava && mProcessExitHandled)) return;
        int[] copy = mTerminalColors.clone();
        mutateBackend(() -> mBackend.setColors(copy));
    }

    private void applyInitialColorConfig(SessionBackend backend) {
        if (!mTerminalColorsKnown) {
            System.arraycopy(TerminalColors.COLOR_SCHEME.mDefaultColors, 0,
                mTerminalColors, 0, TextStyle.NUM_INDEXED_COLORS);
            mTerminalColorsKnown = true;
        }
        backend.setColors(mTerminalColors.clone());
        if (mColorSchemeKnown) backend.setColorScheme(mDarkColorScheme);
    }

    private void applyResizeWindowPolicy(SessionBackend backend) {
        try {
            backend.setResizeWindowEnabled(mResizeWindowEnabled);
        } catch (RuntimeException failure) {
            Logger.logWarn(mClient, LOG_TAG, "Failed to apply resize-window policy: " + failure.getMessage());
        }
    }

    private void applyTerminfoName(SessionBackend backend) {
        if (mTerminfoName != null) backend.setTerminfoName(mTerminfoName);
    }

    private void applyXtversion(SessionBackend backend) {
        if (mXtversionIdentity != null) backend.setXtversion(mXtversionIdentity);
    }

    private void applyCursorDefaults(SessionBackend backend) {
        if (mCursorDefaultsKnown)
            backend.setCursorDefaults(mDefaultCursorStyle, mDefaultCursorBlink);
    }

    private void reapplyColorConfig() {
        if (mLegacyJava || mBackend == null || mBackendClosed || mProcessExitHandled) return;
        if (mTerminalColorsKnown) {
            int[] copy = mTerminalColors.clone();
            mutateBackend(() -> mBackend.setColors(copy));
        }
        if (mColorSchemeKnown) {
            boolean dark = mDarkColorScheme;
            mutateBackend(() -> mBackend.setColorScheme(dark));
        }
    }

    private void clearFocusState() {
        mWindowFocused = false;
    }

    /** Finish this terminal session by sending SIGKILL to the shell. */
    public void finishIfRunning() {
        clearPendingResizeRequests();
        synchronized (this) {
            if (!isRunning() || mReaped || mShellPid <= 0) return;
            try {
                Os.kill(mShellPid, OsConstants.SIGKILL);
            } catch (ErrnoException e) {
                Logger.logWarn(mClient, LOG_TAG, "Failed sending SIGKILL: " + e.getMessage());
            }
        }
    }

    /** Cleanup resources when the process exits. */
    void cleanupResources(int exitStatus) {
        synchronized (this) {
            mShellPid = -1;
            mShellExitStatus = exitStatus;
            mReaped = true;
        }

        // Stop the reader and writer threads, and close the I/O streams
        mTerminalToProcessIOQueue.close();
        mProcessToTerminalIOQueue.close();
        if (mLegacyJava) {
            synchronized (this) {
                int fd = mTerminalFileDescriptor;
                if (fd >= 0) {
                    JNI.close(fd);
                    mTerminalFileDescriptor = -1;
                }
            }
        }
    }

    private void resizeLegacyPty(int rows, int columns, int cellWidth, int cellHeight) {
        synchronized (this) {
            int fd = mTerminalFileDescriptor;
            if (fd >= 0) JNI.setPtyWindowSize(fd, rows, columns, cellWidth, cellHeight);
        }
    }

    private void sendOutbound(byte[] data, int offset, int count) {
        if (count <= 0) return;
        OutboundSink sink = mOutboundSink;
        if (sink == null) {
            Logger.logWarn(mClient, LOG_TAG, "Dropped outbound terminal data: transport closed");
            return;
        }
        if (!mOutboundBuffer.offer(data, offset, count)) {
            Logger.logError(mClient, LOG_TAG,
                "Outbound terminal staging buffer full: dropped " + count + " bytes");
            return;
        }
        mOutboundBuffer.flush(sink::offer);
    }

    private void mutateBackend(Runnable operation) {
        if (mLegacyJava) {
            operation.run();
            return;
        }
        try {
            operation.run();
        } finally {
            drainRepliesAndState();
        }
    }

    private int drainRepliesAndState() {
        int drained;
        try {
            drained = drainReplies();
        } finally {
            try {
                String title = mBackend.getTitle();
                if (!Objects.equals(mLastTitle, title)) {
                    String oldTitle = mLastTitle;
                    mLastTitle = title;
                    titleChanged(oldTitle, title);
                }
            } finally {
                try {
                    syncProgress();
                } finally {
                    try {
                        syncSemanticPrompt();
                    } finally {
                        try {
                            syncProgramStatus();
                        } finally {
                            try {
                                syncNotifications();
                            } finally {
                                try {
                                    syncClipboard();
                                } finally {
                                    try {
                                        syncResizeRequest();
                                    } finally {
                                        try {
                                            syncRenderHeld();
                                        } finally {
                                            syncCurrentWorkingDirectory();
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        return drained;
    }

    private void syncRenderHeld() {
        boolean held = !mLegacyJava && !mBackendClosed && mBackend != null && mBackend.isRenderHeld();
        if (held == mRenderHeld) return;
        mRenderHeld = held;
        if (mClient != null) mClient.onRenderHoldChanged(this, held);
    }

    private void clearRenderHeld() {
        if (!mRenderHeld) return;
        mRenderHeld = false;
        if (mClient != null) mClient.onRenderHoldChanged(this, false);
    }

    private void syncProgress() {
        TerminalProgress progress = mBackend.getProgress();
        if (progress == null) progress = TerminalProgress.NONE;
        if (progress.equals(mProgress)) return;
        mProgress = progress;
        if (mClient != null) mClient.onProgressChanged(this);
    }

    private void syncSemanticPrompt() {
        if (mBackend.takeSemanticPromptReset()) clearSemanticPromptState();
        List<TerminalSemanticPrompt> events = mBackend.takeSemanticPrompts();
        if (events == null) return;
        for (int i = 0; i < events.size(); i++) {
            TerminalSemanticPrompt event = events.get(i);
            if (event == null) continue;
            mLastSemanticPrompt = event;
            mSemanticPromptState = event.state;
            if (mClient != null) mClient.onSemanticPrompt(this, event);
        }
    }

    private void syncProgramStatus() {
        List<TerminalProgramStatus> records = mBackend.getProgramStatusRecords();
        if (records == null) records = Collections.emptyList();
        if (records.equals(mProgramStatus)) return;
        mProgramStatus = Collections.unmodifiableList(new ArrayList<>(records));
        if (mClient != null) mClient.onProgramStatusChanged(this, mProgramStatus);
    }

    private void syncCurrentWorkingDirectory() {
        String directory = mBackend.getCurrentWorkingDirectory();
        if (Objects.equals(directory, mCurrentWorkingDirectory)) return;
        mCurrentWorkingDirectory = directory;
        if (mClient != null) mClient.onCurrentWorkingDirectoryChanged(this);
    }

    private void syncNotifications() {
        if (mBackend.takeNotificationsReset()) clearNotifications();
        List<TerminalNotification> notifications = mBackend.takeNotifications();
        if (notifications == null) return;
        for (int i = 0; i < notifications.size(); i++) deliverNotification(notifications.get(i));
    }

    private void syncResizeRequest() {
        if (mLegacyJava || mBackend == null || mBackendClosed) return;
        // Leave the pending request for the session main thread instead of consuming it here.
        if (Thread.currentThread() != mMainThread) return;
        int[] request;
        try {
            request = mBackend.takeResizeRequest();
        } catch (RuntimeException failure) {
            Logger.logWarn(mClient, LOG_TAG, "Ignored unreadable resize-window request: " + failure.getMessage());
            return;
        }
        if (request == null) return;
        if (mApplyingResizeRequest || !mResizeWindowEnabled || mProcessExitHandled
                || mShellPid <= 0) return;
        if (request.length != 2) return;
        int rows = request[0];
        int columns = request[1];
        if (rows < 0 || columns < 0) return;
        if (rows == 0) rows = mRows;
        if (columns == 0) columns = mColumns;
        if (rows < 1 || columns < 1) return;
        rows = Math.min(rows, MAX_RESIZE_DIMENSION);
        columns = Math.min(columns, MAX_RESIZE_DIMENSION);
        if (rows == mRows && columns == mColumns) return;
        if (mCellWidthPixels <= 0 || mCellHeightPixels <= 0) return;
        boolean resized = false;
        mApplyingResizeRequest = true;
        try {
            updateSize(columns, rows, mCellWidthPixels, mCellHeightPixels);
            resized = true;
        } catch (RuntimeException failure) {
            Logger.logWarn(mClient, LOG_TAG, "Ignored resize-window request: " + failure.getMessage());
        } finally {
            mApplyingResizeRequest = false;
        }
        if (resized && mClient != null) notifyScreenUpdate();
    }

    private void syncClipboard() {
        if (mBackend.takeClipboardReset()) cancelPendingClipboardRequests();
        List<TerminalClipboardCapture> captures = mBackend.takeClipboardRequests();
        if (captures == null) return;
        long nowMillis = System.nanoTime() / 1_000_000L;
        for (int i = 0; i < captures.size(); i++) deliverClipboardCapture(captures.get(i), nowMillis);
    }

    private void deliverClipboardCapture(TerminalClipboardCapture capture, long nowMillis) {
        if (capture == null || capture.content == null || capture.terminator == null) return;
        GhosttyOscProtocol.Result<TerminalClipboardRequest> parsed =
            mProtocolPolicy.parseClipboardRequest(capture.content, 0, capture.content.length,
                capture.terminator);
        if (parsed.status != GhosttyOscProtocol.ParseStatus.OK || parsed.value == null) return;
        TerminalClipboardRequest request = parsed.value;
        TerminalProtocolPolicy.ClipboardDecision decision =
            mProtocolPolicy.evaluateClipboardRequest(request, nowMillis);
        switch (decision.action) {
            case READ_ALLOWED: {
                String text = mClient != null
                    ? mClient.readClipboardForOsc52(this, request.selection) : null;
                sendClipboardReply(request.readReply(text));
                break;
            }
            case EMPTY_READ_REPLY:
                sendClipboardReply(decision.replyBytes);
                break;
            case WRITE_ALLOWED:
                if (!mBackendClosed && !mProcessExitHandled
                        && Thread.currentThread() == mMainThread)
                    performClipboardWrite(request);
                break;
            case WRITE_REQUIRES_CONFIRMATION:
                if (mBackendClosed || mProcessExitHandled || mClient == null
                        || !mClient.canConfirmClipboardWrites(this)) {
                    mProtocolPolicy.cancelPendingClipboardWrite(decision.pendingRequestId);
                    break;
                }
                mClient.onClipboardWriteRequested(this, decision.pendingRequestId, request);
                break;
            default:
                break;
        }
    }

    /** Synchronous Kitty clipboard (OSC 5522) read decision for the native bridge. */
    TerminalKittyClipboard.ReadResult readClipboardForKitty(int location, String[] mimes, boolean list,
                                                            String name, boolean granted,
                                                            boolean canRemember) {
        String selection = TerminalKittyClipboard.selectionForLocation(location);
        if (selection == null || !mProtocolPolicy.isClipboardSelectionAllowed(selection))
            return TerminalKittyClipboard.ReadResult.denied();
        boolean wantsText = TerminalKittyClipboard.requestsText(mimes);
        if ((mimes == null || mimes.length == 0) && !list)
            return TerminalKittyClipboard.ReadResult.unsupported();
        if (mimes != null && mimes.length > 0 && !wantsText)
            return TerminalKittyClipboard.ReadResult.unsupported();
        if (!granted) {
            TerminalProtocolPolicy.ClipboardDecision decision =
                mProtocolPolicy.evaluateClipboardRequest(new TerminalClipboardRequest(
                    selection, TerminalClipboardRequest.Kind.READ, null),
                    System.nanoTime() / 1_000_000L);
            if (decision.action != TerminalProtocolPolicy.ClipboardAction.READ_ALLOWED) {
                return decision.rateLimited
                    ? TerminalKittyClipboard.ReadResult.busy()
                    : TerminalKittyClipboard.ReadResult.denied();
            }
        }
        if (mBackendClosed || mProcessExitHandled || mClient == null)
            return TerminalKittyClipboard.ReadResult.denied();
        String text = mClient.readClipboardForOsc52(this, selection);
        if (text != null
                && (text.length() > TerminalClipboardRequest.MAX_READ_REPLY_TEXT_BYTES
                    || text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                       > TerminalClipboardRequest.MAX_READ_REPLY_TEXT_BYTES))
            text = null;
        boolean available = text != null;
        return TerminalKittyClipboard.ReadResult.success(wantsText ? text : null, available, false);
    }

    /** Synchronous Kitty clipboard (OSC 5522) write decision for the native bridge. */
    TerminalKittyClipboard.WriteResult writeClipboardForKitty(int location, String[] mimes,
                                                              byte[][] contents, String name,
                                                              boolean granted, boolean canRemember) {
        String selection = TerminalKittyClipboard.selectionForLocation(location);
        if (selection == null || !mProtocolPolicy.isClipboardSelectionAllowed(selection))
            return TerminalKittyClipboard.WriteResult.denied();
        TerminalKittyClipboard.ParsedWrite parsed =
            TerminalKittyClipboard.parseWrite(selection, mimes, contents);
        if (parsed.status != TerminalKittyClipboard.RESULT_SUCCESS)
            return new TerminalKittyClipboard.WriteResult(parsed.status, false);
        TerminalClipboardRequest request = parsed.request;
        if (!mProtocolPolicy.isClipboardWritesEnabled())
            return TerminalKittyClipboard.WriteResult.denied();
        if (granted || mProtocolPolicy.isClipboardWritesAlwaysAllowed())
            return writeClipboardForKittyDirect(request);
        if (mBackendClosed || mProcessExitHandled || mClient == null
                || !mClient.canConfirmClipboardWrites(this))
            return TerminalKittyClipboard.WriteResult.denied();
        // Coalesce retries so confirmation cannot stack or overwrite out of order.
        if (mProtocolPolicy.pendingClipboardRequestCount() > 0) cancelPendingClipboardRequests();
        TerminalProtocolPolicy.ClipboardDecision decision = mProtocolPolicy.evaluateClipboardRequest(
            request, System.nanoTime() / 1_000_000L);
        switch (decision.action) {
            case WRITE_REQUIRES_CONFIRMATION:
                mClient.onClipboardWriteRequested(this, decision.pendingRequestId, request);
                return TerminalKittyClipboard.WriteResult.busy();
            case WRITE_DENIED_QUEUE_FULL:
                return TerminalKittyClipboard.WriteResult.busy();
            default:
                return TerminalKittyClipboard.WriteResult.denied();
        }
    }

    private TerminalKittyClipboard.WriteResult writeClipboardForKittyDirect(
            TerminalClipboardRequest request) {
        if (Thread.currentThread() != mMainThread || mBackendClosed || mProcessExitHandled
                || mClient == null)
            return TerminalKittyClipboard.WriteResult.denied();
        try {
            if (!mClient.onClipboardWrite(this, request))
                return TerminalKittyClipboard.WriteResult.denied();
        } catch (RuntimeException e) {
            Logger.logStackTraceWithMessage(mClient, LOG_TAG,
                "Failed native clipboard write", e);
            return TerminalKittyClipboard.WriteResult.ioError();
        }
        // Deferred confirmation never sends a positive reply back to the pinned
        // parser, so the Android host does not record persisted password grants.
        return TerminalKittyClipboard.WriteResult.success(false);
    }

    private void sendClipboardReply(byte[] reply) {
        sendProtocolReply(reply, "OSC 52");
    }

    /** Queue a whole bounded host reply after pending parser replies, dropping it whole when full. */
    private boolean sendProtocolReply(byte[] reply, String description) {
        if (reply == null || reply.length == 0) return false;
        if (mBackendClosed || mProcessExitHandled || mShellPid <= 0 || mOutboundSink == null) return false;
        OutboundSink sink = mOutboundSink;
        // Make room from staged bytes first, then drain pending parser replies ahead of this reply.
        mOutboundBuffer.flush(sink::offer);
        drainReplies();
        if (!mOutboundBuffer.offer(reply, 0, reply.length)) {
            Logger.logWarn(mClient, LOG_TAG, "Dropped " + description + " reply: outbound staging buffer full");
            return false;
        }
        mOutboundBuffer.flush(sink::offer);
        return true;
    }

    private void deliverNotification(TerminalNotification notification) {
        if (notification == null || mClient == null) return;
        // Close needs no Android permission and must still cancel a posted notification.
        if (!notification.close && !mClient.canPostNotifications(this)) {
            mClient.onNotificationBlocked(this, TerminalSessionClient.NotificationBlockReason.PERMISSION_DENIED);
            return;
        }
        boolean focused = mClient.isSessionFocused(this);
        boolean visible = mClient.isSessionVisible(this);
        TerminalProtocolPolicy.NotificationDecision decision =
            mProtocolPolicy.decideNotification(notification, focused, visible, System.nanoTime() / 1_000_000L);
        if (decision != TerminalProtocolPolicy.NotificationDecision.ALLOWED) {
            if (decision == TerminalProtocolPolicy.NotificationDecision.DENIED_DISABLED)
                mClient.onNotificationBlocked(this, TerminalSessionClient.NotificationBlockReason.DISABLED);
            return;
        }
        if (!notification.close) mNotificationPosted = true;
        mClient.onNotification(this, notification);
    }

    /** Moves pending replies toward the PTY; returns how many bytes left the backend. */
    private int drainReplies() {
        SessionTransport transport = mTransport;
        OutboundSink sink = null;
        if (transport != null) sink = transport::offer;
        else if (!mLegacyJava) sink = mOutboundSink;
        if (mLegacyJava || sink == null) {
            // No live transport: drain bounded replies explicitly so native memory
            // stays bounded; replies are discarded only after the process exited.
            int drained = 0;
            if (mLegacyJava) {
                byte[] replies = mBackend.drainReplies();
                if (replies != null && replies.length > 0) {
                    drained = replies.length;
                    sendOutbound(replies, 0, replies.length);
                }
            } else {
                while (true) {
                    byte[] replies = mBackend.drainReplies(OUTBOUND_STAGE_LIMIT);
                    if (replies == null || replies.length == 0) break;
                    drained += replies.length;
                    Logger.logWarn(mClient, LOG_TAG,
                        "Dropped " + replies.length + " terminal replies after transport closed");
                }
            }
            return drained;
        }
        int drained = 0;
        while (true) {
            mOutboundBuffer.flush(sink::offer);
            int room = mOutboundBuffer.remainingCapacity();
            if (room <= 0) break;
            byte[] replies = mBackend.drainReplies(room);
            if (replies == null || replies.length == 0) break;
            if (!mOutboundBuffer.offer(replies, 0, replies.length))
                throw new IllegalStateException("Terminal reply staging buffer overflow");
            drained += replies.length;
            mOutboundBuffer.flush(sink::offer);
        }
        return drained;
    }

    private void closeBackendOnce() {
        if (mBackend != null && !mBackendClosed) {
            clearPendingResizeRequests();
            mBackendClosed = true;
            try {
                mBackend.close();
            } finally {
                clearRenderHeld();
                clearFocusState();
                clearProgress();
                clearSemanticPromptState();
                clearProgramStatus();
                clearCurrentWorkingDirectory();
                clearNotifications();
                cancelPendingClipboardRequests();
            }
        }
    }

    private void closeBackendOnStartupFailure(Throwable failure) {
        if (mBackend == null || mBackendClosed) return;
        clearPendingResizeRequests();
        mBackendClosed = true;
        try {
            mBackend.close();
        } catch (RuntimeException | Error closeFailure) {
            failure.addSuppressed(closeFailure);
        } finally {
            clearRenderHeld();
            clearFocusState();
            clearProgress();
            clearSemanticPromptState();
            clearProgramStatus();
            clearCurrentWorkingDirectory();
            clearNotifications();
            cancelPendingClipboardRequests();
        }
    }

    @Override
    public void titleChanged(String oldTitle, String newTitle) {
        mClient.onTitleChanged(this);
    }

    public synchronized boolean isRunning() {
        return mShellPid != -1;
    }

    /** Only valid if not {@link #isRunning()}. */
    public synchronized int getExitStatus() {
        return mShellExitStatus;
    }

    @Override
    public void onCopyTextToClipboard(String text) {
        mClient.onCopyTextToClipboard(this, text);
    }

    @Override
    public void onPasteTextFromClipboard() {
        mClient.onPasteTextFromClipboard(this);
    }

    @Override
    public void onBell() {
        mClient.onBell(this);
    }

    @Override
    public void onColorsChanged() {
        if (mClient != null) mClient.onColorsChanged(this);
    }

    public int getPid() {
        return mShellPid;
    }

    /** Returns the shell's working directory or null if it was unavailable. */
    public String getCwd() {
        if (mShellPid < 1) {
            return null;
        }
        try {
            final String cwdSymlink = String.format("/proc/%s/cwd/", mShellPid);
            String outputPath = new File(cwdSymlink).getCanonicalPath();
            String outputPathWithTrailingSlash = outputPath;
            if (!outputPath.endsWith("/")) {
                outputPathWithTrailingSlash += '/';
            }
            if (!cwdSymlink.equals(outputPathWithTrailingSlash)) {
                return outputPath;
            }
        } catch (IOException | SecurityException e) {
            Logger.logStackTraceWithMessage(mClient, LOG_TAG, "Error getting current directory", e);
        }
        return null;
    }

    private static FileDescriptor wrapFileDescriptor(int fileDescriptor, TerminalSessionClient client) {
        FileDescriptor result = new FileDescriptor();
        try {
            Field descriptorField;
            try {
                descriptorField = FileDescriptor.class.getDeclaredField("descriptor");
            } catch (NoSuchFieldException e) {
                // For desktop java:
                descriptorField = FileDescriptor.class.getDeclaredField("fd");
            }
            descriptorField.setAccessible(true);
            descriptorField.set(result, fileDescriptor);
        } catch (NoSuchFieldException | IllegalAccessException | IllegalArgumentException e) {
            Logger.logStackTraceWithMessage(client, LOG_TAG, "Error accessing FileDescriptor#descriptor private field", e);
            System.exit(1);
        }
        return result;
    }

    private void drainInboundOnce() {
        if (mLegacyJava) {
            int bytesRead = mProcessToTerminalIOQueue.read(mReceiveBuffer, false);
            if (bytesRead <= 0) return;
            final int length = bytesRead;
            mBackend.feed(mReceiveBuffer, length);
            notifyScreenUpdate();
            return;
        }
        drainNativeInbound();
    }

    private void drainNativeInbound() {
        SessionTransport transport = mTransport;
        if (transport == null) return;
        boolean fedAny = false;
        boolean refilled = false;
        while (true) {
            if (!mOutboundBuffer.flush(transport)) break;
            // Replies from earlier input must move ahead of older staged bytes and new input.
            int drained = drainReplies();
            if (mInboundLength == 0) {
                if (refilled) break;
                int bytesRead = mProcessToTerminalIOQueue.read(mReceiveBuffer, false);
                if (bytesRead <= 0) break;
                transport.onInboundConsumed();
                mInboundOffset = 0;
                mInboundLength = bytesRead;
                refilled = true;
            }
            int length = Math.min(mInboundLength, NATIVE_FEED_CHUNK);
            int consumed = mBackend.feedChunk(mReceiveBuffer, mInboundOffset, length);
            if (consumed > 0) {
                mInboundOffset += consumed;
                mInboundLength -= consumed;
                fedAny = true;
            }
            int released = drainRepliesAndState();
            if (consumed == length) continue;
            // Feed paused on the reply reserve; retry only if draining made room.
            if (consumed == 0 && released == 0 && drained == 0) break;
        }
        if (fedAny) notifyScreenUpdate();
    }

    private void handleLegacyExit(int exitCode) {
        cleanupResources(exitCode);
        try {
            mBackend.complete(exitCode);
            notifyScreenUpdate();
        } finally {
            try {
                closeBackendOnce();
            } finally {
                mClient.onSessionFinished(TerminalSession.this);
            }
        }
    }

    private void handleExperimentalExit(int exitCode) {
        try {
            drainNativeInboundOnExit();
        } finally {
            finishExperimentalExit(exitCode);
        }
    }

    private void drainNativeInboundOnExit() {
        boolean fedAny = false;
        while (true) {
            if (mInboundLength == 0) {
                int bytesRead = mProcessToTerminalIOQueue.read(mReceiveBuffer, false);
                if (bytesRead <= 0) break;
                if (mTransport != null) mTransport.onInboundConsumed();
                mInboundOffset = 0;
                mInboundLength = bytesRead;
            }
            int length = Math.min(mInboundLength, NATIVE_FEED_CHUNK);
            int consumed = mBackend.feedChunk(mReceiveBuffer, mInboundOffset, length);
            if (consumed > 0) {
                mInboundOffset += consumed;
                mInboundLength -= consumed;
                fedAny = true;
            }
            boolean dropped = false;
            while (true) {
                byte[] replies = mBackend.drainReplies(OUTBOUND_STAGE_LIMIT);
                if (replies == null || replies.length == 0) break;
                dropped = true;
                Logger.logWarn(mClient, LOG_TAG,
                    "Dropped " + replies.length + " terminal replies after process exit");
            }
            // Retry a paused feed once draining made room for the rest of the batch.
            if (consumed == 0 && dropped) continue;
            if (consumed == 0) break;
        }
        if (fedAny) notifyScreenUpdate();
    }

    private void finishExperimentalExit(int exitCode) {
        synchronized (this) {
            mShellPid = -1;
            mShellExitStatus = exitCode;
            mReaped = true;
            mTransport = null;
            mOutboundSink = null;
        }
        try {
            mutateBackend(() -> mBackend.complete(exitCode));
            notifyScreenUpdate();
        } finally {
            try {
                closeBackendOnce();
            } finally {
                mOutboundBuffer.close();
                mTerminalToProcessIOQueue.close();
                mProcessToTerminalIOQueue.close();
                mClient.onSessionFinished(TerminalSession.this);
            }
        }
    }

    @SuppressLint("HandlerLeak")
    class MainThreadHandler extends Handler {

        @Override
        public void handleMessage(Message msg) {
            if (msg.what == MSG_NEW_INPUT) {
                // Reset before reading so input written concurrently after the queue is drained
                // can schedule the next wakeup and only one `MSG_NEW_INPUT` remains queued at a time.
                mNewInputMessagePending.set(false);
                if (mProcessExitHandled || mBackend == null || mBackendClosed) return;
                drainInboundOnce();
            } else if (msg.what == MSG_RESUME) {
                mResumeMessagePending.set(false);
                if (mProcessExitHandled || mBackend == null || mBackendClosed) return;
                if (mLegacyJava) return;
                drainNativeInbound();
            } else if (msg.what == MSG_PROCESS_EXITED) {
                if (mProcessExitHandled || mBackend == null || mBackendClosed) return;
                mProcessExitHandled = true;
                int exitCode = (Integer) msg.obj;
                if (mLegacyJava) {
                    try {
                        drainInboundOnce();
                    } finally {
                        handleLegacyExit(exitCode);
                    }
                } else {
                    handleExperimentalExit(exitCode);
                }
            }
        }

    }

}
