package com.termux.app.ghostty;

import androidx.annotation.Nullable;

import com.termux.shared.logger.Logger;
import com.termux.terminal.GhosttyBackendFactory;
import com.termux.terminal.SessionBackendFactory;

/** Debug-only selector for the opt-in Ghostty backend. */
public final class GhosttyDebugSupport {

    private static final String LOG_TAG = "GhosttyDebugSupport";

    private GhosttyDebugSupport() { }

    @Nullable
    public static SessionBackendFactory getFactoryOrNull() {
        if (!GhosttyBackendFactory.isRuntimeSupported()) {
            Logger.logWarn(LOG_TAG, "Ghostty backend unavailable on this device; using Java for new session");
            return null;
        }
        Logger.logInfo(LOG_TAG, "Using Ghostty backend for new session");
        return GhosttyBackendFactory.getFactory();
    }

}
