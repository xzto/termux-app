package com.termux.app;

import android.content.Context;

import androidx.annotation.NonNull;

import com.termux.shared.logger.Logger;
import com.termux.shared.shell.command.environment.UnixShellEnvironment;
import com.termux.shared.termux.TermuxConstants;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;

/**
 * Environment overrides for libghostty-vt sessions. Named after this emulator, not the
 * Ghostty application, so TERM never claims the upstream ghostty terminfo entry.
 */
final class GhosttySessionEnvironment {

    static final String TERM = "xterm-termux-ghostty";
    static final String FALLBACK_TERM = "xterm-256color";
    static final String COLORTERM = "truecolor";
    static final String TERM_PROGRAM = "termux-ghostty";
    static final String ENV_TERM_PROGRAM_VERSION = "TERM_PROGRAM_VERSION";
    static final String XTVERSION_PRODUCT = "Termux";
    static final int XTVERSION_LIMIT = 128;

    private static final String LOG_TAG = "GhosttySessionEnvironment";
    private static final String TERMINFO_ENTRY = "x/xterm-termux-ghostty";
    private static final String TERMINFO_ASSET = "terminfo/" + TERMINFO_ENTRY;
    private static final int MAX_TERMINFO_BYTES = 64 * 1024;

    private GhosttySessionEnvironment() { }

    /** Installs the bundled terminfo entry into $HOME/.terminfo if no entry resolves yet. */
    static synchronized boolean ensureTerminfoInstalled(@NonNull Context context) {
        return ensureTerminfoInstalled(context, TermuxConstants.TERMUX_PREFIX_DIR_PATH,
            TermuxConstants.TERMUX_HOME_DIR_PATH);
    }

    static synchronized boolean ensureTerminfoInstalled(@NonNull Context context,
                                                        @NonNull String prefixPath,
                                                        @NonNull String homePath) {
        if (hasTerminfoEntry(prefixPath, homePath)) return true;

        File directory = new File(homePath, ".terminfo/x");
        File entry = new File(directory, "xterm-termux-ghostty");
        File tempFile = null;
        try {
            if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) {
                Logger.logError(LOG_TAG, "Failed to create terminfo directory \"" + directory + "\"");
                return false;
            }
            try (InputStream in = context.getAssets().open(TERMINFO_ASSET)) {
                tempFile = File.createTempFile("xterm-termux-ghostty", ".tmp", directory);
                try (FileOutputStream out = new FileOutputStream(tempFile)) {
                    byte[] buffer = new byte[8192];
                    int total = 0;
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        total += read;
                        if (total > MAX_TERMINFO_BYTES) {
                            throw new IOException("Bundled terminfo entry exceeds " + MAX_TERMINFO_BYTES + " bytes");
                        }
                        out.write(buffer, 0, read);
                    }
                    if (total == 0) throw new IOException("Bundled terminfo entry is empty");
                }
            }
            // Re-check before the rename so a concurrently created entry is never replaced.
            if (hasTerminfoEntry(prefixPath, homePath)) return true;
            if (!tempFile.renameTo(entry)) {
                if (hasTerminfoEntry(prefixPath, homePath)) return true;
                Logger.logError(LOG_TAG, "Failed to install bundled terminfo entry to \"" + entry + "\"");
                return false;
            }
            tempFile = null;
            return true;
        } catch (IOException | RuntimeException e) {
            Logger.logErrorExtended(LOG_TAG, "Failed to install bundled terminfo entry to \""
                + entry + "\": " + e);
            return false;
        } finally {
            if (tempFile != null) {
                //noinspection ResultOfMethodCallIgnored
                tempFile.delete();
            }
        }
    }

    static boolean hasTerminfoEntry(@NonNull String prefixPath, @NonNull String homePath) {
        return hasTerminfoUnder(prefixPath + "/share/terminfo")
            || hasTerminfoUnder(prefixPath + "/lib/terminfo")
            || hasTerminfoUnder(homePath + "/.terminfo");
    }

    private static boolean hasTerminfoUnder(@NonNull String directory) {
        File entry = new File(directory, TERMINFO_ENTRY);
        return entry.isFile() || new File(directory, TERMINFO_ENTRY + ".gz").isFile();
    }

    /** TERM chosen for a Ghostty session; keep environment and XTGETTCAP TN in sync. */
    @NonNull
    static String getTerm(boolean terminfoAvailable) {
        return terminfoAvailable ? TERM : FALLBACK_TERM;
    }

    /** Bounded printable-ASCII XTVERSION reply; avoids claiming a Ghostty identity. */
    @NonNull
    static String getXtversion(@NonNull String version) {
        StringBuilder suffix = new StringBuilder();
        String trimmed = version.trim();
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c >= 0x20 && c <= 0x7e) suffix.append(c);
        }
        StringBuilder reply = new StringBuilder(XTVERSION_PRODUCT);
        if (suffix.length() > 0) reply.append(' ').append(suffix);
        if (reply.length() > XTVERSION_LIMIT) reply.setLength(XTVERSION_LIMIT);
        return reply.toString().trim();
    }

    @NonNull
    static HashMap<String, String> getEnvironment(boolean terminfoAvailable, @NonNull String version) {
        HashMap<String, String> environment = new HashMap<>();
        environment.put(UnixShellEnvironment.ENV_TERM, getTerm(terminfoAvailable));
        environment.put(UnixShellEnvironment.ENV_COLORTERM, COLORTERM);
        environment.put("TERM_PROGRAM", TERM_PROGRAM);
        environment.put(ENV_TERM_PROGRAM_VERSION, version);
        return environment;
    }

}
