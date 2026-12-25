package com.termux.terminal;

/**
 * Selected once per session. Create before spawning the child; a failing factory
 * must release partially acquired resources. The session closes a returned backend
 * even if child startup fails. Java construction can invoke TerminalOutput callbacks.
 */
public interface SessionBackendFactory {
    SessionBackend create(TerminalOutput output, int columns, int rows,
                          int cellWidthPixels, int cellHeightPixels, Integer transcriptRows,
                          TerminalSessionClient client);

    /** Legacy Java backend kept selectable for tests until it is removed. */
    SessionBackendFactory JAVA = JavaSessionBackend::new;
}
