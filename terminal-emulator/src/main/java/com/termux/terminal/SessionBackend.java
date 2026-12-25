package com.termux.terminal;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;

/**
 * One parser, owned and called serially by the session's main thread. The selected
 * factory is fixed before subprocess creation; never feed another parser in parallel.
 * Completion or close ends process input, not display ownership. Only the session
 * owns the PTY and sends the single onSessionFinished callback.
 */
interface SessionBackend extends AutoCloseable {
    /** Consume the first length bytes synchronously; throw IllegalStateException after complete or close. */
    void feed(byte[] bytes, int length);

    /**
     * Consume up to length bytes from offset, returning how many were consumed.
     * A backend may return less than length when its bounded reply buffer is full;
     * leave the remainder queued and retry after draining replies. Never replay
     * consumed bytes. Default consumes all through the legacy feed path.
     */
    default int feedChunk(byte[] bytes, int offset, int length) {
        if (length == 0) return 0;
        if (offset == 0) {
            feed(bytes, length);
            return length;
        }
        byte[] slice = new byte[length];
        System.arraycopy(bytes, offset, slice, 0, length);
        feed(slice, length);
        return length;
    }

    /**
     * Transfer at most maxBytes pending replies in order. Returns an empty array
     * when none are pending or the backend is closed. maxBytes must be >= 0.
     */
    default byte[] drainReplies(int maxBytes) {
        if (maxBytes < 0) throw new IllegalArgumentException("maxBytes < 0");
        if (maxBytes == 0) return new byte[0];
        return drainReplies();
    }

    /**
     * Accept pixel-only changes as well as grid changes. After complete or close,
     * leave the retained native frame unchanged.
     */
    void resize(int columns, int rows, int cellWidthPixels, int cellHeightPixels);

    /** After complete or close, leave the retained native frame unchanged. */
    void reset();

    /** Rebinding remains safe after complete or close. */
    void updateTerminalSessionClient(TerminalSessionClient client);

    /**
     * Current title, null if unset. The session compares titles after draining replies.
     */
    String getTitle();

    /** Whether this backend can encode platform-neutral key events. */
    default boolean supportsKeyEncoding() { return false; }

    /**
     * Encode one key event using the terminal's current modes without mutating the VT.
     * Returns null when unsupported or on encode failure, and an empty array when the
     * event is consumed with no output.
     */
    default byte[] encodeKey(TerminalKeyEvent event) { return null; }

    /** Latest bounded OSC 9;4 progress; clears on reset, completion and close. */
    default TerminalProgress getProgress() { return TerminalProgress.NONE; }

    /** Latest sanitized local path from OSC 7/1337; null when unset, invalid, reset or closed. */
    default String getCurrentWorkingDirectory() { return null; }

    /** True while synchronized output (mode 2026) requests redraw deferral. */
    default boolean isRenderHeld() { return false; }

    /** Notifications emitted since the last call. */
    default List<TerminalNotification> takeNotifications() { return Collections.emptyList(); }

    /** True once after a reset event that clears already delivered notifications. */
    default boolean takeNotificationsReset() { return false; }

    /** Raw OSC 52 clipboard captures since the last call. */
    default List<TerminalClipboardCapture> takeClipboardRequests() { return Collections.emptyList(); }

    /** True once after a reset event that clears queued or partial OSC 52 state. */
    default boolean takeClipboardReset() { return false; }

    /** Updates the host dark/light color scheme. */
    default void setColorScheme(boolean dark) { }

    /** Pushes 256 palette colors followed by foreground, background and cursor; default no-op. */
    default void setColors(int[] colors) { }

    /** Encodes CSI ? 997;1/2 n when mode 2031 is enabled and a scheme is set, else null. */
    default byte[] encodeColorScheme() { return null; }

    /** Encodes CSI I/O when focus reporting (mode 1004) is enabled, else null. */
    default byte[] encodeFocus(boolean gained) { return null; }

    /** Paste user clipboard text through the backend; false when unsupported. */
    default boolean pasteText(String text) { return false; }

    /** Paste bounded raw PNG clipboard content; false when unsupported or closed. */
    default boolean pasteImage(byte[] imagePng) { return false; }

    /** Enables CSI 8 t resize-window requests. */
    default void setResizeWindowEnabled(boolean enabled) { }

    /** Latest pending resize request as effective {rows, columns}, or null. */
    default int[] takeResizeRequest() { return null; }

    /** Sets the XTGETTCAP TN terminfo name. */
    default void setTerminfoName(String name) { }

    /** Sets the XTVERSION identity reply. */
    default void setXtversion(String identity) { }

    /** Sets the DECSCUSR default cursor style and blink. */
    default void setCursorDefaults(int style, boolean blink) { }

    /** OSC 133 shell integration events since the last call. */
    default List<TerminalSemanticPrompt> takeSemanticPrompts() { return Collections.emptyList(); }

    /** True once after a reset or RIS that clears pending semantic prompt state. */
    default boolean takeSemanticPromptReset() { return false; }

    /** Current bounded OSC 7501 program status records. */
    default List<TerminalProgramStatus> getProgramStatusRecords() { return Collections.emptyList(); }

    /** Backend-neutral viewport for rendering, selection and transcript consumers. */
    TerminalViewport getViewport();

    /** Backend-neutral graphics provider; null when disabled. */
    default TerminalGraphics getGraphics() { return null; }

    /**
     * Return an owned active-grid snapshot. An adapter must retain its latest frame and
     * title on completion or close, before releasing native state, for post-exit reads.
     */
    SessionFrame getFrame();

    /**
     * Transfer all pending parser replies, in order, exactly once. Drain after factory
     * creation and each feed, resize, reset and complete, before the next operation.
     * Return an empty array if empty or closed. An overflow is a fatal operation failure
     * after consumption, never a retry. Implementations with more pending replies than
     * the legacy 4 KiB cap may keep the rest queued for drainReplies(int).
     */
    byte[] drainReplies();

    /** Append completionText(exitStatus) after final output. No-op if already completed or closed. */
    void complete(int exitStatus);

    /** Release resources once, even on early abort without completion. Retain display and title. */
    @Override
    void close();

    static byte[] completionText(int exitStatus) {
        String text = "\r\n[Process completed";
        if (exitStatus > 0) text += " (code " + exitStatus + ")";
        else if (exitStatus < 0) text += " (signal " + (-(long) exitStatus) + ")";
        return (text + " - press Enter]").getBytes(StandardCharsets.UTF_8);
    }
}
