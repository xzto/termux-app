package com.termux.terminal;

/** Test-only native parser. TerminalSession alone owns transport and callbacks. */
final class GhosttySessionBackend implements SessionBackend {
    static final SessionBackendFactory FACTORY = GhosttySessionBackend::new;

    private final GhosttyVt vt;
    private final TerminalOutput output;
    private final GhosttyViewport viewport;
    private SessionFrame frame;
    private String title;
    private boolean completed;
    private boolean closed;

    private GhosttySessionBackend(TerminalOutput output, int columns, int rows, int cellWidth,
                                  int cellHeight, Integer transcriptRows, TerminalSessionClient client) {
        vt = new GhosttyVt(columns, rows, cellWidth, cellHeight);
        this.output = output;
        viewport = new GhosttyViewport(vt);
        try {
            capture();
        } catch (RuntimeException | Error failure) {
            vt.close();
            throw failure;
        }
    }

    private void captureTitle() {
        String next = vt.title();
        title = next.isEmpty() ? null : next;
    }

    private void capture() {
        // Retain the latest readable copy of each, even if the other copy fails.
        try {
            frame = new SessionFrame(vt.snapshot());
        } catch (RuntimeException | Error failure) {
            try {
                captureTitle();
            } catch (RuntimeException | Error titleFailure) {
                failure.addSuppressed(titleFailure);
            }
            throw failure;
        }
        captureTitle();
    }

    private void refresh() {
        viewport.invalidate();
        capture();
        dispatchEvents();
    }

    private void dispatchEvents() {
        int events = vt.takeEvents();
        if (output == null) return;
        if ((events & GhosttyVt.EVENT_BELL) != 0) output.onBell();
        if ((events & GhosttyVt.EVENT_COLORS) != 0) output.onColorsChanged();
    }

    private void mutate(Runnable operation) {
        try {
            operation.run();
        } catch (RuntimeException | Error failure) {
            // Overflow can follow consumption. Never replay or mask the original failure.
            try {
                refresh();
            } catch (RuntimeException | Error snapshotFailure) {
                failure.addSuppressed(snapshotFailure);
            }
            throw failure;
        }
        refresh();
    }

    @Override public void feed(byte[] bytes, int length) {
        if (completed || closed) throw new IllegalStateException("Session backend is closed");
        mutate(() -> vt.feed(bytes, 0, length));
    }

    @Override public void resize(int columns, int rows, int cellWidth, int cellHeight) {
        if (completed || closed) return;
        mutate(() -> vt.resize(columns, rows, cellWidth, cellHeight));
    }

    @Override public void reset() {
        if (completed || closed) return;
        mutate(vt::reset);
    }

    @Override public void updateTerminalSessionClient(TerminalSessionClient client) { }
    @Override public String getTitle() { return title; }
    @Override public TerminalEmulator getEmulator() { return null; }
    @Override public TerminalViewport getViewport() { return viewport; }
    @Override public SessionFrame getFrame() { return frame; }
    @Override public byte[] drainReplies() { return closed ? new byte[0] : vt.drainReplies(); }

    @Override public void complete(int exitStatus) {
        if (completed || closed) return;
        try {
            byte[] text = SessionBackend.completionText(exitStatus);
            feed(text, text.length);
        } finally {
            completed = true;
        }
    }

    @Override public void close() {
        if (closed) return;
        // Keep the display readable after the native handle is released.
        viewport.freeze();
        closed = true;
        vt.close();
    }
}
