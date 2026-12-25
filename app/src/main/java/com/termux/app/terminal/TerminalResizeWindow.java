package com.termux.app.terminal;

import android.content.Context;

import androidx.annotation.NonNull;

import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.shell.TermuxShellManager;
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.termux.terminal.TerminalSession;

import java.util.ArrayList;

/** Opt-in CSI 8 t resize-window policy; default Java sessions ignore requests. */
public final class TerminalResizeWindow {

    private TerminalResizeWindow() {
    }

    public static void applyPolicy(@NonNull Context context, @NonNull TerminalSession session) {
        TermuxAppSharedProperties properties = TermuxAppSharedProperties.init(context);
        session.setResizeWindowEnabled(properties.isTerminalResizeWindowEnabled());
    }

    /** Reapply the opt-in resize-window setting to live sessions. */
    public static void onPreferenceChanged(@NonNull Context context) {
        TermuxShellManager shellManager = TermuxShellManager.getShellManager();
        if (shellManager == null) return;
        for (TermuxSession termuxSession : new ArrayList<>(shellManager.mTermuxSessions)) {
            TerminalSession session = termuxSession.getTerminalSession();
            if (session != null) applyPolicy(context, session);
        }
    }

}
