package com.termux.terminal;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;

/**
 * The interface for communication between {@link TerminalSession} and its client. It is used to
 * send callbacks to the client when {@link TerminalSession} changes or for sending other
 * back data to the client like logs.
 */
public interface TerminalSessionClient {

    void onTextChanged(@NonNull TerminalSession changedSession);

    void onTitleChanged(@NonNull TerminalSession changedSession);

    void onSessionFinished(@NonNull TerminalSession finishedSession);

    void onCopyTextToClipboard(@NonNull TerminalSession session, String text);

    void onPasteTextFromClipboard(@Nullable TerminalSession session);

    void onBell(@NonNull TerminalSession session);

    enum NotificationBlockReason { DISABLED, PERMISSION_DENIED }

    default void onNotification(@NonNull TerminalSession session, @NonNull TerminalNotification notification) { }

    default void onNotificationsCleared(@NonNull TerminalSession session) { }

    /** Whether Android currently allows posting a terminal notification for this session. */
    default boolean canPostNotifications(@NonNull TerminalSession session) { return true; }

    /** Called instead of silently dropping a notification blocked by settings or Android permission. */
    default void onNotificationBlocked(@NonNull TerminalSession session,
                                       @NonNull NotificationBlockReason reason) { }

    /** Whether this client can show an explicit main-thread confirmation dialog for a clipboard write. */
    default boolean canConfirmClipboardWrites(@NonNull TerminalSession session) { return false; }

    /** Ask the user to confirm a pending OSC 52/Kitty clipboard write or clear; cancel it on dismissal. */
    default void onClipboardWriteRequested(@NonNull TerminalSession session, long pendingRequestId,
                                           @NonNull TerminalClipboardRequest request) { }

    /**
     * Called on the main thread only after explicit confirmation; performs the actual clipboard
     * write. Returns true only when Android accepted the write.
     */
    default boolean onClipboardWrite(@NonNull TerminalSession session,
                                     @NonNull TerminalClipboardRequest request) { return false; }

    /** Called when pending clipboard requests are cancelled or cleared by reset, close or policy changes. */
    default void onClipboardRequestsCleared(@NonNull TerminalSession session) { }

    /** Clipboard text for an explicitly enabled OSC 52/Kitty read on the main thread; null replies empty. */
    @Nullable
    default String readClipboardForOsc52(@NonNull TerminalSession session, @NonNull String selection) { return null; }

    /** Bounded PNG clipboard bytes for an explicitly enabled Kitty image/png read on the main thread; null replies empty. */
    @Nullable
    default byte[] readClipboardImageForKitty(@NonNull TerminalSession session, @NonNull String selection) { return null; }

    /** Whether the session's terminal is visible to the user for notification suppression. */
    default boolean isSessionVisible(@NonNull TerminalSession session) { return false; }

    /** Whether the session's terminal has window focus for notification suppression. */
    default boolean isSessionFocused(@NonNull TerminalSession session) { return false; }

    void onColorsChanged(@NonNull TerminalSession session);

    default void onProgressChanged(@NonNull TerminalSession session) { }

    /** OSC 133 shell integration event on the main thread. */
    default void onSemanticPrompt(@NonNull TerminalSession session,
                                  @NonNull TerminalSemanticPrompt event) { }

    /** Pending semantic prompt state was cleared by reset, RIS, close or removal. */
    default void onSemanticPromptCleared(@NonNull TerminalSession session) { }

    /** OSC 7501 program status records changed; empty means every record was cleared. */
    default void onProgramStatusChanged(@NonNull TerminalSession session,
                                        @NonNull List<TerminalProgramStatus> records) { }

    /** Latest sanitized OSC 7/1337 current directory changed on the main thread. */
    default void onCurrentWorkingDirectoryChanged(@NonNull TerminalSession session) { }

    /** Synchronized output (mode 2026) hold started or ended on the main thread. */
    default void onRenderHoldChanged(@NonNull TerminalSession session, boolean held) { }

    void onTerminalCursorStateChange(boolean state);

    void setTerminalShellPid(@NonNull TerminalSession session, int pid);



    Integer getTerminalCursorStyle();



    void logError(String tag, String message);

    void logWarn(String tag, String message);

    void logInfo(String tag, String message);

    void logDebug(String tag, String message);

    void logVerbose(String tag, String message);

    void logStackTraceWithMessage(String tag, String message, Exception e);

    void logStackTrace(String tag, Exception e);

    boolean hasLogLevelDebug();

    boolean hasLogLevelVerbose();

}
