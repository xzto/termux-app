package com.termux.app;

import androidx.annotation.NonNull;

import com.termux.shared.shell.command.environment.UnixShellEnvironment;

import java.io.File;
import java.util.HashMap;

/**
 * Environment overrides for opt-in libghostty-vt sessions. Named after this emulator, not the
 * Ghostty application, so TERM never claims the upstream ghostty terminfo entry.
 */
final class GhosttySessionEnvironment {

    static final String TERM = "xterm-termux-ghostty";
    static final String FALLBACK_TERM = "xterm-256color";
    static final String COLORTERM = "truecolor";
    static final String TERM_PROGRAM = "termux-ghostty";
    static final String ENV_TERM_PROGRAM_VERSION = "TERM_PROGRAM_VERSION";

    private static final String TERMINFO_ENTRY = "x/xterm-termux-ghostty";

    private GhosttySessionEnvironment() { }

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
