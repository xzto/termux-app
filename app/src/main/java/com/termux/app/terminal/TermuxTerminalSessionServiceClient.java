package com.termux.app.terminal;

import android.app.Service;

import androidx.annotation.NonNull;

import com.termux.app.TermuxService;
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.termux.shared.termux.terminal.TermuxTerminalSessionClientBase;
import com.termux.terminal.TerminalNotification;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;

/** The {@link TerminalSessionClient} implementation that may require a {@link Service} for its interface methods. */
public class TermuxTerminalSessionServiceClient extends TermuxTerminalSessionClientBase {

    private static final String LOG_TAG = "TermuxTerminalSessionServiceClient";

    private final TermuxService mService;

    public TermuxTerminalSessionServiceClient(TermuxService service) {
        this.mService = service;
    }

    @Override
    public boolean canPostNotifications(@NonNull TerminalSession session) {
        return TerminalNotifications.canPost(mService);
    }

    @Override
    public void onNotificationBlocked(@NonNull TerminalSession session,
                                      @NonNull TerminalSessionClient.NotificationBlockReason reason) {
        TerminalNotifications.showBlockedFeedback(mService,
            reason == TerminalSessionClient.NotificationBlockReason.PERMISSION_DENIED);
    }

    @Override
    public void onNotification(@NonNull TerminalSession session, @NonNull TerminalNotification notification) {
        TerminalNotifications.show(mService, session, notification);
    }

    @Override
    public void onNotificationsCleared(@NonNull TerminalSession session) {
        TerminalNotifications.clear(mService, session);
    }

    @Override
    public void setTerminalShellPid(@NonNull TerminalSession terminalSession, int pid) {
        TermuxSession termuxSession = mService.getTermuxSessionForTerminalSession(terminalSession);
        if (termuxSession != null)
            termuxSession.getExecutionCommand().mPid = pid;
    }

}
