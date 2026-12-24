package com.termux.terminal;

/** Raw bounded OSC 52 capture; content excludes the introducer and terminator. */
final class TerminalClipboardCapture {
    final byte[] content;
    final GhosttyOscProtocol.Terminator terminator;

    TerminalClipboardCapture(byte[] content, GhosttyOscProtocol.Terminator terminator) {
        this.content = content;
        this.terminator = terminator;
    }
}
