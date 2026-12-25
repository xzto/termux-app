package com.termux.terminal;

/** The default parser keeps the existing emulator and its direct TerminalOutput writes. */
final class JavaSessionBackend implements SessionBackend {
    private static final byte[] NO_REPLIES = new byte[0];
    private final TerminalEmulator emulator;
    private boolean acceptingInput = true;

    JavaSessionBackend(TerminalOutput output, int columns, int rows, int cellWidthPixels,
                       int cellHeightPixels, Integer transcriptRows, TerminalSessionClient client) {
        emulator = new TerminalEmulator(output, columns, rows, cellWidthPixels, cellHeightPixels, transcriptRows, client);
    }

    @Override public void feed(byte[] bytes, int length) {
        if (!acceptingInput) throw new IllegalStateException("Process input has ended");
        if (length < 0 || length > bytes.length) throw new IndexOutOfBoundsException();
        emulator.append(bytes, length);
    }

    @Override public void resize(int columns, int rows, int cellWidthPixels, int cellHeightPixels) {
        emulator.resize(columns, rows, cellWidthPixels, cellHeightPixels);
    }

    @Override public void reset() {
        emulator.reset();
    }

    @Override public void setColors(int[] colors) {
        emulator.setDefaultColors(colors);
    }

    @Override public void updateTerminalSessionClient(TerminalSessionClient client) {
        emulator.updateTerminalSessionClient(client);
    }

    @Override public boolean pasteText(String text) {
        if (!acceptingInput || text == null) return false;
        emulator.paste(text);
        return true;
    }

    @Override public String getTitle() { return emulator.getTitle(); }
    @Override public TerminalEmulator getEmulator() { return emulator; }
    @Override public TerminalViewport getViewport() { return emulator; }
    @Override public SessionFrame getFrame() { return null; }
    @Override public byte[] drainReplies() { return NO_REPLIES; }

    @Override public void complete(int exitStatus) {
        if (!acceptingInput) return;
        // Commit before append: emulator callbacks can synchronously re-enter the session.
        acceptingInput = false;
        byte[] text = SessionBackend.completionText(exitStatus);
        emulator.append(text, text.length);
    }

    @Override public void close() { acceptingInput = false; }
}
