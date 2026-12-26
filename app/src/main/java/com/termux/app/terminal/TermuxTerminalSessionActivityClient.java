package com.termux.app.terminal;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.media.AudioAttributes;
import android.media.SoundPool;
import android.text.TextUtils;
import android.widget.ListView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.R;
import com.termux.shared.interact.ShareUtils;
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.termux.shared.termux.interact.TextInputDialogUtils;
import com.termux.app.TermuxActivity;
import com.termux.shared.termux.terminal.TermuxTerminalSessionClientBase;
import com.termux.shared.termux.TermuxConstants;
import com.termux.app.TermuxService;
import com.termux.app.terminal.io.ExtraKeysThemeColors;
import com.termux.app.terminal.io.TerminalToolbarTextInputView;
import com.termux.shared.termux.extrakeys.ExtraKeysView;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.shared.termux.terminal.io.BellHandler;
import com.termux.shared.logger.Logger;
import com.termux.terminal.ConfigFilePolicy;
import com.termux.terminal.TerminalClipboardRequest;
import com.termux.terminal.TerminalColors;
import com.termux.terminal.TerminalNotification;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;
import com.termux.terminal.TerminalViewport;
import com.termux.terminal.TextStyle;
import com.termux.view.TerminalView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** The {@link TerminalSessionClient} implementation that may require an {@link Activity} for its interface methods. */
public class TermuxTerminalSessionActivityClient extends TermuxTerminalSessionClientBase {

    private final TermuxActivity mActivity;

    private static final int MAX_SESSIONS = 10;

    private SoundPool mBellSoundPool;

    private int mBellSoundId;

    private static final class PendingClipboardPrompt {
        final TerminalSession session;
        final long requestId;
        AlertDialog dialog;
        boolean handled;

        PendingClipboardPrompt(TerminalSession session, long requestId) {
            this.session = session;
            this.requestId = requestId;
        }
    }

    private final List<PendingClipboardPrompt> mClipboardPrompts = new ArrayList<>();
    private boolean mWindowFocused;
    private Typeface mTerminalTypeface = Typeface.MONOSPACE;

    private static final String LOG_TAG = "TermuxTerminalSessionActivityClient";

    public TermuxTerminalSessionActivityClient(TermuxActivity activity) {
        this.mActivity = activity;
    }

    /**
     * Should be called when mActivity.onCreate() is called
     */
    public void onCreate() {
        // Set terminal fonts and colors
        checkForFontAndColors();
    }

    /**
     * Should be called when mActivity.onStart() is called
     */
    public void onStart() {
        // Reload the selected light/dark theme in case system night mode changed while stopped.
        checkForFontAndColors();
        // The service has connected, but data may have changed since we were last in the foreground.
        // Get the session stored in shared preferences stored by {@link #onStop} if its valid,
        // otherwise get the last session currently running.
        if (mActivity.getTermuxService() != null) {
            mActivity.getTermuxService().refreshTerminalNotificationPolicy();
            mActivity.getTermuxService().refreshTerminalClipboardPolicy();
            mActivity.getTermuxService().refreshTerminalResizeWindowPolicy();
            mActivity.getTermuxService().refreshTerminalColorScheme();
            mActivity.getTermuxService().refreshTerminalCursorDefaults();
            setCurrentSession(getCurrentStoredSessionOrLast());
            termuxSessionListNotifyUpdated();
        }

        // The current terminal session may have changed while being away, force
        // a refresh of the displayed terminal.
        mActivity.getTerminalView().onScreenUpdated();
    }

    /**
     * Should be called when mActivity.onResume() is called
     */
    public void onResume() {
        // Just initialize the mBellSoundPool and load the sound, otherwise bell might not run
        // the first time bell key is pressed and play() is called, since sound may not be loaded
        // quickly enough before the call to play(). https://stackoverflow.com/questions/35435625
        loadBellSoundPool();
    }

    /**
     * Should be called when mActivity.onPause() is called
     */
    public void onPause() {
        TerminalView view = mActivity.getTerminalView();
        if (view != null) view.wakeRenderHold();
    }

    /**
     * Should be called when mActivity.onStop() is called
     */
    public void onStop() {
        // Store current session in shared preferences so that it can be restored later in
        // {@link #onStart} if needed.
        setCurrentStoredSession();
        mWindowFocused = false;
        syncCurrentSessionFocus();

        // Release mBellSoundPool resources, specially to prevent exceptions like the following to be thrown
        // java.util.concurrent.TimeoutException: android.media.SoundPool.finalize() timed out after 10 seconds
        // Bell is not played in background anyways
        // Related: https://stackoverflow.com/a/28708351/14686958
        releaseBellSoundPool();
        cancelClipboardPromptsOnBackground();
        onPause();
    }

    /**
     * Should be called when mActivity.reloadActivityStyling() is called
     */
    public void onReloadActivityStyling() {
        // Set terminal fonts and colors
        checkForFontAndColors();
    }

    public void onWindowFocusChanged(boolean hasFocus) {
        mWindowFocused = hasFocus;
        syncCurrentSessionFocus();
    }

    private void syncCurrentSessionFocus() {
        TerminalSession session = mActivity.getCurrentSession();
        if (session != null)
            session.setWindowFocused(mWindowFocused && mActivity.isVisible());
    }



    @Override
    public void onTextChanged(@NonNull TerminalSession changedSession) {
        if (!mActivity.isVisible()) return;

        if (mActivity.getCurrentSession() == changedSession) mActivity.getTerminalView().onScreenUpdated();
    }

    @Override
    public void onRenderHoldChanged(@NonNull TerminalSession changedSession, boolean held) {
        if (mActivity.getCurrentSession() != changedSession) return;
        TerminalView view = mActivity.getTerminalView();
        if (view != null) view.onRenderHoldChanged(held);
    }

    @Override
    public void onTitleChanged(@NonNull TerminalSession updatedSession) {
        if (!mActivity.isVisible()) return;

        termuxSessionListNotifyUpdated();
    }

    @Override
    public void onSessionFinished(@NonNull TerminalSession finishedSession) {
        TermuxService service = mActivity.getTermuxService();

        if (service == null || service.wantsToStop()) {
            // The service wants to stop as soon as possible.
            mActivity.finishActivityIfNotFinishing();
            return;
        }

        int index = service.getIndexOfSession(finishedSession);

        // For plugin commands that expect the result back, we should immediately close the session
        // and send the result back instead of waiting fo the user to press enter.
        // The plugin can handle/show errors itself.
        boolean isPluginExecutionCommandWithPendingResult = false;
        TermuxSession termuxSession = service.getTermuxSession(index);
        if (termuxSession != null) {
            isPluginExecutionCommandWithPendingResult = termuxSession.getExecutionCommand().isPluginExecutionCommandWithPendingResult();
            if (isPluginExecutionCommandWithPendingResult)
                Logger.logVerbose(LOG_TAG, "The \"" + finishedSession.mSessionName + "\" session will be force finished automatically since result in pending.");
        }

        if (mActivity.isVisible() && finishedSession != mActivity.getCurrentSession()) {
            // Show toast for non-current sessions that exit.
            // Verify that session was not removed before we got told about it finishing:
            if (index >= 0)
                mActivity.showToast(toToastTitle(finishedSession) + " - exited", true);
        }

        if (mActivity.getPackageManager().hasSystemFeature(PackageManager.FEATURE_LEANBACK)) {
            // On Android TV devices we need to use older behaviour because we may
            // not be able to have multiple launcher icons.
            if (service.getTermuxSessionsSize() > 1 || isPluginExecutionCommandWithPendingResult) {
                removeFinishedSession(finishedSession);
            }
        } else {
            // Keep the finished buffer for any process that exits within terminal-exit-retain-ms of
            // start; otherwise auto-close on any exit code.
            long lifetimeMs = finishedSession.getProcessLifetimeMs();
            long retainThresholdMs = getExitRetainThresholdMs();
            boolean retain = lifetimeMs < retainThresholdMs && !isPluginExecutionCommandWithPendingResult;
            Logger.logDebug(LOG_TAG, "Session exit: code=" + finishedSession.getExitStatus()
                + ", lifetimeMs=" + lifetimeMs + ", retainMs=" + retainThresholdMs
                + ", action=" + (retain ? "retain" : "close"));
            if (!retain) {
                removeFinishedSession(finishedSession);
            }
        }
    }

    private long getExitRetainThresholdMs() {
        TermuxAppSharedProperties properties = mActivity.getProperties();
        return properties != null
            ? properties.getTerminalExitRetainMs()
            : TermuxPropertyConstants.DEFAULT_IVALUE_TERMINAL_EXIT_RETAIN_MS;
    }

    @Override
    public void onCopyTextToClipboard(@NonNull TerminalSession session, String text) {
        if (!mActivity.isVisible()) return;

        ShareUtils.copyTextToClipboard(mActivity, text);
    }

    @Override
    public void onPasteTextFromClipboard(@Nullable TerminalSession session) {
        if (!mActivity.isVisible()) return;

        TerminalSession targetSession = session != null ? session : mActivity.getCurrentSession();
        if (targetSession != null)
            TerminalClipboard.pasteFromClipboard(mActivity, targetSession);
    }

    /** Paste through the session so native backends can emit Kitty mode 5522 events. */
    static boolean pasteText(@NonNull TerminalSession session, @NonNull String text) {
        return session.pasteText(text);
    }

    @Override
    public boolean canPostNotifications(@NonNull TerminalSession session) {
        return TerminalNotifications.canPost(mActivity);
    }

    @Override
    public void onNotificationBlocked(@NonNull TerminalSession session,
                                      @NonNull TerminalSessionClient.NotificationBlockReason reason) {
        TerminalNotifications.showBlockedFeedback(mActivity,
            reason == TerminalSessionClient.NotificationBlockReason.PERMISSION_DENIED);
    }

    @Override
    public void onNotification(@NonNull TerminalSession session, @NonNull TerminalNotification notification) {
        TerminalNotifications.show(mActivity, session, notification);
    }

    @Override
    public void onNotificationsCleared(@NonNull TerminalSession session) {
        TerminalNotifications.clear(mActivity, session);
    }

    @Override
    public boolean canConfirmClipboardWrites(@NonNull TerminalSession session) {
        return mActivity.isVisible() && !mActivity.isFinishing() && TerminalClipboard.isMainThread();
    }

    @Override
    public void onClipboardWriteRequested(@NonNull TerminalSession session, long pendingRequestId,
                                          @NonNull TerminalClipboardRequest request) {
        if (!canConfirmClipboardWrites(session)) {
            session.cancelClipboardWrite(pendingRequestId);
            return;
        }
        PendingClipboardPrompt pending = new PendingClipboardPrompt(session, pendingRequestId);
        AlertDialog dialog = new AlertDialog.Builder(mActivity)
            .setTitle(TerminalClipboard.promptTitle(mActivity, request))
            .setMessage(TerminalClipboard.promptMessage(mActivity, request))
            .setPositiveButton(R.string.action_clipboard_allow, (d, which) -> {
                if (resolveClipboardPrompt(pending))
                    pending.session.confirmClipboardWrite(pending.requestId);
            })
            .setNeutralButton(R.string.action_clipboard_always_allow, (d, which) -> {
                if (!resolveClipboardPrompt(pending)) return;
                if (!pending.session.confirmClipboardWrite(pending.requestId)) return;
                if (TerminalClipboard.setWritesAlwaysAllowed(mActivity, true)) {
                    pending.session.setClipboardWritesAlwaysAllowed(true);
                    TerminalClipboard.onPreferenceChanged(mActivity);
                }
            })
            .setNegativeButton(android.R.string.cancel, (d, which) -> {
                if (resolveClipboardPrompt(pending))
                    pending.session.cancelClipboardWrite(pending.requestId);
            })
            .create();
        pending.dialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (resolveClipboardPrompt(pending))
                pending.session.cancelClipboardWrite(pending.requestId);
        });
        mClipboardPrompts.add(pending);
        dialog.show();
    }

    @Override
    public boolean onClipboardWrite(@NonNull TerminalSession session,
                                    @NonNull TerminalClipboardRequest request) {
        if (!mActivity.isVisible() || !TerminalClipboard.isMainThread()) {
            Logger.logWarn(LOG_TAG, "Ignored terminal clipboard write while activity is not foreground");
            return false;
        }
        if (!TerminalClipboard.apply(mActivity, request)) {
            Logger.logWarn(LOG_TAG, "Terminal clipboard write failed");
            return false;
        }
        return true;
    }

    @Override
    public void onClipboardRequestsCleared(@NonNull TerminalSession session) {
        List<PendingClipboardPrompt> dismissed = new ArrayList<>();
        for (int i = mClipboardPrompts.size() - 1; i >= 0; i--) {
            PendingClipboardPrompt pending = mClipboardPrompts.get(i);
            if (pending.session == session) {
                pending.handled = true;
                mClipboardPrompts.remove(i);
                dismissed.add(pending);
            }
        }
        for (PendingClipboardPrompt pending : dismissed) {
            if (pending.dialog != null) pending.dialog.dismiss();
        }
    }

    @Override
    @Nullable
    public String readClipboardForOsc52(@NonNull TerminalSession session, @NonNull String selection) {
        if (!mActivity.isVisible() || !TerminalClipboard.isMainThread()) return null;
        return TerminalClipboard.read(mActivity);
    }

    @Override
    @Nullable
    public byte[] readClipboardImageForKitty(@NonNull TerminalSession session, @NonNull String selection) {
        if (!mActivity.isVisible() || !TerminalClipboard.isMainThread()) return null;
        return TerminalClipboard.readImagePng(mActivity);
    }

    private boolean resolveClipboardPrompt(PendingClipboardPrompt pending) {
        if (pending.handled) return false;
        pending.handled = true;
        mClipboardPrompts.remove(pending);
        return true;
    }

    private void cancelClipboardPromptsOnBackground() {
        List<PendingClipboardPrompt> prompts = new ArrayList<>(mClipboardPrompts);
        TermuxService service = mActivity.getTermuxService();
        if (service != null) {
            for (TermuxSession termuxSession : new ArrayList<>(service.getTermuxSessions())) {
                TerminalSession session = termuxSession.getTerminalSession();
                if (session != null) session.cancelPendingClipboardRequests();
            }
        }
        for (PendingClipboardPrompt pending : prompts) {
            pending.session.cancelPendingClipboardRequests();
        }
        mClipboardPrompts.clear();
        for (PendingClipboardPrompt pending : prompts) {
            pending.handled = true;
            if (pending.dialog != null && pending.dialog.isShowing()) pending.dialog.dismiss();
        }
    }

    @Override
    public boolean isSessionVisible(@NonNull TerminalSession session) {
        return mActivity.isVisible() && mActivity.getCurrentSession() == session;
    }

    @Override
    public boolean isSessionFocused(@NonNull TerminalSession session) {
        return isSessionVisible(session) && mWindowFocused;
    }

    @Override
    public void onBell(@NonNull TerminalSession session) {
        if (!mActivity.isVisible()) return;

        switch (mActivity.getProperties().getBellBehaviour()) {
            case TermuxPropertyConstants.IVALUE_BELL_BEHAVIOUR_VIBRATE:
                BellHandler.getInstance(mActivity).doBell();
                break;
            case TermuxPropertyConstants.IVALUE_BELL_BEHAVIOUR_BEEP:
                loadBellSoundPool();
                if (mBellSoundPool != null)
                    mBellSoundPool.play(mBellSoundId, 1.f, 1.f, 1, 0, 1.f);
                break;
            case TermuxPropertyConstants.IVALUE_BELL_BEHAVIOUR_IGNORE:
                // Ignore the bell character.
                break;
        }
    }

    @Override
    public void onColorsChanged(@NonNull TerminalSession changedSession) {
        if (mActivity.getCurrentSession() == changedSession) {
            updateBackgroundColor();
            updateExtraKeysColors();
        }
    }

    @Override
    public void onProgressChanged(@NonNull TerminalSession changedSession) {
        if (!mActivity.isVisible()) return;

        termuxSessionListNotifyUpdated();
    }

    @Override
    public void onTerminalCursorStateChange(boolean enabled) {
        // Do not start cursor blinking thread if activity is not visible
        if (enabled && !mActivity.isVisible()) {
            Logger.logVerbose(LOG_TAG, "Ignoring call to start cursor blinking since activity is not visible");
            return;
        }

        // If cursor is to enabled now, then start cursor blinking if blinking is enabled
        // otherwise stop cursor blinking
        mActivity.getTerminalView().setTerminalCursorBlinkerState(enabled, false);
    }

    @Override
    public void setTerminalShellPid(@NonNull TerminalSession terminalSession, int pid) {
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return;
        
        TermuxSession termuxSession = service.getTermuxSessionForTerminalSession(terminalSession);
        if (termuxSession != null)
            termuxSession.getExecutionCommand().mPid = pid;
    }


    /**
     * Should be called when mActivity.onResetTerminalSession() is called
     */
    public void onResetTerminalSession() {
        // Ensure blinker starts again after reset if cursor blinking was disabled before reset like
        // with "tput civis" which would have called onTerminalCursorStateChange()
        mActivity.getTerminalView().setTerminalCursorBlinkerState(true, true);
    }



    @Override
    public Integer getTerminalCursorStyle() {
        return mActivity.getProperties().getTerminalCursorStyle();
    }



    /** Load mBellSoundPool */
    private synchronized void loadBellSoundPool() {
        if (mBellSoundPool == null) {
            mBellSoundPool = new SoundPool.Builder().setMaxStreams(1).setAudioAttributes(
                new AudioAttributes.Builder().setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).build()).build();

            try {
                mBellSoundId = mBellSoundPool.load(mActivity, com.termux.shared.R.raw.bell, 1);
            } catch (Exception e){
                // Catch java.lang.RuntimeException: Unable to resume activity {com.termux/com.termux.app.TermuxActivity}: android.content.res.Resources$NotFoundException: File res/raw/bell.ogg from drawable resource ID
                Logger.logStackTraceWithMessage(LOG_TAG, "Failed to load bell sound pool", e);
            }
        }
    }

    /** Release mBellSoundPool resources */
    private synchronized void releaseBellSoundPool() {
        if (mBellSoundPool != null) {
            mBellSoundPool.release();
            mBellSoundPool = null;
        }
    }



    /** Try switching to session. */
    public void setCurrentSession(TerminalSession session) {
        if (session == null) return;

        TerminalSession previous = mActivity.getCurrentSession();
        if (mActivity.getTerminalView().attachSession(session)) {
            // notify about switched session if not already displaying the session
            notifyOfSessionChange();
        }
        if (previous != null && previous != session)
            previous.setWindowFocused(false);
        syncCurrentSessionFocus();

        // We call the following even when the session is already being displayed since config may
        // be stale, like current session not selected or scrolled to.
        checkAndScrollToSession(session);
        updateBackgroundColor();
        updateExtraKeysColors();
    }

    void notifyOfSessionChange() {
        if (!mActivity.isVisible()) return;

        if (!mActivity.getProperties().areTerminalSessionChangeToastsDisabled()) {
            TerminalSession session = mActivity.getCurrentSession();
            mActivity.showToast(toToastTitle(session), false);
        }
    }

    public void switchToSession(boolean forward) {
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return;

        TerminalSession currentTerminalSession = mActivity.getCurrentSession();
        int index = service.getIndexOfSession(currentTerminalSession);
        int size = service.getTermuxSessionsSize();
        if (forward) {
            if (++index >= size) index = 0;
        } else {
            if (--index < 0) index = size - 1;
        }

        TermuxSession termuxSession = service.getTermuxSession(index);
        if (termuxSession != null)
            setCurrentSession(termuxSession.getTerminalSession());
    }

    public void switchToSession(int index) {
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return;

        TermuxSession termuxSession = service.getTermuxSession(index);
        if (termuxSession != null)
            setCurrentSession(termuxSession.getTerminalSession());
    }

    @SuppressLint("InflateParams")
    public void renameSession(final TerminalSession sessionToRename) {
        if (sessionToRename == null) return;

        TextInputDialogUtils.textInput(mActivity, R.string.title_rename_session, sessionToRename.mSessionName, R.string.action_rename_session_confirm, text -> {
            renameSession(sessionToRename, text);
            termuxSessionListNotifyUpdated();
        }, -1, null, -1, null, null);
    }

    private void renameSession(TerminalSession sessionToRename, String text) {
        if (sessionToRename == null) return;
        sessionToRename.mSessionName = text;
        TermuxService service = mActivity.getTermuxService();
        if (service != null) {
            TermuxSession termuxSession = service.getTermuxSessionForTerminalSession(sessionToRename);
            if (termuxSession != null)
                termuxSession.getExecutionCommand().shellName = text;
        }
    }

    public void addNewSession(boolean isFailSafe, String sessionName) {
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return;

        if (service.getTermuxSessionsSize() >= MAX_SESSIONS) {
            new AlertDialog.Builder(mActivity).setTitle(R.string.title_max_terminals_reached).setMessage(R.string.msg_max_terminals_reached)
                .setPositiveButton(android.R.string.ok, null).show();
        } else {
            TerminalSession currentSession = mActivity.getCurrentSession();

            String workingDirectory;
            if (currentSession == null) {
                workingDirectory = mActivity.getProperties().getDefaultWorkingDirectory();
            } else {
                workingDirectory = currentSession.getCwd();
            }

            TermuxSession newTermuxSession = service.createTermuxSession(null, null, null, workingDirectory, isFailSafe, sessionName);
            if (newTermuxSession == null) return;

            TerminalSession newTerminalSession = newTermuxSession.getTerminalSession();
            setCurrentSession(newTerminalSession);

            mActivity.getDrawer().closeDrawers();
        }
    }

    public void setCurrentStoredSession() {
        TerminalSession currentSession = mActivity.getCurrentSession();
        if (currentSession != null)
            mActivity.getPreferences().setCurrentSession(currentSession.mHandle);
        else
            mActivity.getPreferences().setCurrentSession(null);
    }

    /** The current session as stored or the last one if that does not exist. */
    public TerminalSession getCurrentStoredSessionOrLast() {
        TerminalSession stored = getCurrentStoredSession();

        if (stored != null) {
            // If a stored session is in the list of currently running sessions, then return it
            return stored;
        } else {
            // Else return the last session currently running
            TermuxService service = mActivity.getTermuxService();
            if (service == null) return null;

            TermuxSession termuxSession = service.getLastTermuxSession();
            if (termuxSession != null)
                return termuxSession.getTerminalSession();
            else
                return null;
        }
    }

    private TerminalSession getCurrentStoredSession() {
        String sessionHandle = mActivity.getPreferences().getCurrentSession();

        // If no session is stored in shared preferences
        if (sessionHandle == null)
            return null;

        // Check if the session handle found matches one of the currently running sessions
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return null;

        return service.getTerminalSessionForHandle(sessionHandle);
    }

    public void showKillSessionDialog(@Nullable TerminalSession session) {
        if (session == null) return;

        mActivity.runOnUiThread(() -> {
            String identifier = toToastTitle(session);
            if (TextUtils.isEmpty(identifier)) {
                identifier = !TextUtils.isEmpty(session.mSessionName) ? session.mSessionName : session.getTitle();
            }

            new AlertDialog.Builder(mActivity)
                .setIcon(android.R.drawable.ic_dialog_alert)
                .setTitle(R.string.title_kill_session)
                .setMessage(mActivity.getString(R.string.msg_confirm_kill_session, identifier))
                .setPositiveButton(R.string.action_kill_session, (dialog, which) -> {
                    dialog.dismiss();
                    closeSession(session);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        });
    }

    public void removeFinishedSession(TerminalSession finishedSession) {
        // Return pressed with finished session - remove it.
        closeSession(finishedSession);
    }

    public void closeSession(TerminalSession session) {
        TermuxService service = mActivity.getTermuxService();
        if (service == null || session == null) return;

        // Removing a background session must not switch away from the current one.
        TerminalSession currentSession = mActivity.getCurrentSession();
        boolean wasCurrent = currentSession == null || currentSession == session;

        session.setWindowFocused(false);
        int index = service.removeTermuxSession(session);

        int size = service.getTermuxSessionsSize();
        if (size == 0) {
            // There are no sessions to show, so finish the activity.
            mActivity.finishActivityIfNotFinishing();
        } else if (wasCurrent) {
            if (index >= size) {
                index = size - 1;
            }
            TermuxSession termuxSession = service.getTermuxSession(index);
            if (termuxSession != null)
                setCurrentSession(termuxSession.getTerminalSession());
        }
    }

    public void termuxSessionListNotifyUpdated() {
        mActivity.termuxSessionListNotifyUpdated();
    }

    public void checkAndScrollToSession(TerminalSession session) {
        if (!mActivity.isVisible()) return;
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return;

        final int indexOfSession = service.getIndexOfSession(session);
        if (indexOfSession < 0) return;
        final ListView termuxSessionsListView = mActivity.findViewById(R.id.terminal_sessions_list);
        if (termuxSessionsListView == null) return;

        termuxSessionsListView.setItemChecked(indexOfSession, true);
        // Delay is necessary otherwise sometimes scroll to newly added session does not happen
        termuxSessionsListView.postDelayed(() -> termuxSessionsListView.smoothScrollToPosition(indexOfSession), 1000);
    }


    String toToastTitle(TerminalSession session) {
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return null;

        final int indexOfSession = service.getIndexOfSession(session);
        if (indexOfSession < 0) return null;
        StringBuilder toastTitle = new StringBuilder("[" + (indexOfSession + 1) + "]");
        if (!TextUtils.isEmpty(session.mSessionName)) {
            toastTitle.append(" ").append(session.mSessionName);
        }
        String title = session.getTitle();
        if (!TextUtils.isEmpty(title)) {
            // Space to "[${NR}] or newline after session name:
            toastTitle.append(session.mSessionName == null ? " " : "\n");
            toastTitle.append(title);
        }
        return toastTitle.toString();
    }


    /** Font file loaded by {@link #checkForFontAndColors()}; overridden in tests for deterministic paths. */
    File getFontFile() {
        return TermuxConstants.TERMUX_FONT_FILE;
    }

    public void checkForFontAndColors() {
        try {
            File fontFile = ConfigFilePolicy.resolveAllowedFile(getFontFile(),
                TermuxConstants.TERMUX_FILES_DIR);
            TermuxAppSharedProperties properties = mActivity.getProperties();
            TerminalThemes.Result theme = TerminalThemes.apply(mActivity,
                properties != null ? properties.getProperties(true) : null);

            TerminalSession session = mActivity.getCurrentSession();
            TerminalViewport viewport = session != null ? session.getViewport() : null;
            TerminalColors colors = viewport != null ? viewport.getColors() : null;
            if (colors != null) {
                colors.reset();
            }
            TermuxService service = mActivity.getTermuxService();
            if (service != null) service.refreshTerminalColorScheme(theme);
            updateBackgroundColor();
            updateExtraKeysColors();

            final Typeface newTypeface = (fontFile != null && fontFile.length() > 0) ? Typeface.createFromFile(fontFile) : Typeface.MONOSPACE;
            mTerminalTypeface = newTypeface;
            mActivity.getTerminalView().setTypeface(newTypeface);
            updateExtraKeysTypeface();
        } catch (Exception e) {
            Logger.logStackTraceWithMessage(LOG_TAG, "Error in checkForFontAndColors()", e);
        }
    }

    public void updateBackgroundColor() {
        if (!mActivity.isVisible()) return;
        TerminalSession session = mActivity.getCurrentSession();
        TerminalViewport viewport = session != null ? session.getViewport() : null;
        TerminalColors colors = viewport != null ? viewport.getColors() : null;
        if (colors != null) {
            mActivity.getWindow().getDecorView().setBackgroundColor(colors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND]);
        }
    }

    /** Apply the active session palette to the toolbar, falling back to the app theme. */
    public void updateExtraKeysColors() {
        ExtraKeysView extraKeysView = mActivity.getExtraKeysView();
        TerminalToolbarTextInputView textInputView = mActivity.getTerminalToolbarTextInputView();
        if (extraKeysView == null && textInputView == null) return;

        int[] palette = null;
        TerminalSession session = mActivity.getCurrentSession();
        TerminalViewport viewport = session != null ? session.getViewport() : null;
        TerminalColors colors = viewport != null ? viewport.getColors() : null;
        if (colors != null) {
            palette = colors.mCurrentColors;
        } else {
            palette = TerminalColors.COLOR_SCHEME.mDefaultColors;
        }

        ExtraKeysThemeColors themeColors = ExtraKeysThemeColors.fromPalette(palette);
        if (themeColors == null) {
            if (extraKeysView != null) extraKeysView.resetButtonColorsToTheme();
            if (textInputView != null) textInputView.resetToThemeColors();
            return;
        }
        if (extraKeysView != null) {
            extraKeysView.setButtonColors(themeColors.textColor, themeColors.activeTextColor,
                themeColors.backgroundColor, themeColors.activeBackgroundColor);
            extraKeysView.setBorderColor(themeColors.borderColor);
        }
        if (textInputView != null) textInputView.applyTerminalColors(themeColors);
    }

    /** Apply the active terminal typeface to the extra keys toolbar. */
    public void updateExtraKeysTypeface() {
        ExtraKeysView extraKeysView = mActivity.getExtraKeysView();
        if (extraKeysView != null) extraKeysView.setButtonTypeface(mTerminalTypeface);
    }

}
