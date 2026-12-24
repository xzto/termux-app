package com.termux.terminal;

import android.os.Build;

/**
 * Public entry point for the opt-in Ghostty backend. This class is only present in
 * debug builds configured with -PghosttyVt=true.
 */
public final class GhosttyBackendFactory {

    private GhosttyBackendFactory() { }

    /** Returns the Ghostty session backend factory. */
    public static SessionBackendFactory getFactory() {
        return GhosttySessionBackend.FACTORY;
    }

    /**
     * True when this process can load and run the bundled native terminal. Callers that
     * select Ghostty dynamically should fall back to {@link SessionBackendFactory#JAVA}
     * when false; an explicit factory is never downgraded by the session.
     */
    public static boolean isRuntimeSupported() {
        if (Build.VERSION.SDK_INT < 29) return false;
        if (!hasSupportedAbi()) return false;
        try {
            GhosttyVt.ensureLibraryLoaded();
            return true;
        } catch (LinkageError | RuntimeException failure) {
            return false;
        }
    }

    private static boolean hasSupportedAbi() {
        String[] abis = Build.SUPPORTED_ABIS;
        if (abis == null) return false;
        for (String abi : abis) {
            if ("arm64-v8a".equals(abi) || "x86_64".equals(abi)) return true;
        }
        return false;
    }

}
