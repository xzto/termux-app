package com.termux.terminal;

import com.termux.terminal.graphics.GraphicsFrame;
import com.termux.terminal.graphics.ImagePixels;
import com.termux.terminal.graphics.ImagePlacement;
import com.termux.terminal.graphics.ImageSource;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Native parser for the Ghostty backend. TerminalSession alone owns transport and callbacks. */
final class GhosttySessionBackend implements SessionBackend, TerminalGraphics {
    static final SessionBackendFactory FACTORY = GhosttySessionBackend::new;

    private final GhosttyVt vt;
    private final boolean keyboardSupported;
    private final TerminalOutput output;
    private final TerminalSession session;
    private final GhosttyViewport viewport;
    private static final int PENDING_NOTIFICATION_LIMIT = 8;
    private static final int PENDING_CLIPBOARD_LIMIT = 4;
    private static final int PENDING_SEMANTIC_PROMPT_LIMIT = 16;
    private final GhosttyOscProtocol.NotificationAssembler notificationAssembler =
        new GhosttyOscProtocol.NotificationAssembler();
    private final ArrayList<TerminalNotification> pendingNotifications = new ArrayList<>();
    private boolean notificationsReset;
    private final ArrayList<TerminalClipboardCapture> pendingClipboardRequests = new ArrayList<>();
    private boolean clipboardReset;
    private final ArrayList<TerminalSemanticPrompt> pendingSemanticPrompts = new ArrayList<>();
    private boolean semanticPromptReset;
    private long programStatusGeneration = -1L;
    private List<TerminalProgramStatus> programStatus = Collections.emptyList();
    private final ImageSource imageSource = new ImageSource() {
        @Override
        public ImagePixels fetchImage(int protocol, long imageId, long generation, int maxBytes) {
            return fetchGraphicsImage(protocol, imageId, generation, maxBytes);
        }
    };
    private SessionFrame frame;
    private GraphicsFrame graphicsFrame =
        new GraphicsFrame(0L, 0L, -1L, new ImagePlacement[0]);
    private long lastGraphicsNowMs = -1L;
    private String title;
    private String currentWorkingDirectory;
    private TerminalProgress progress = TerminalProgress.NONE;
    private boolean renderHeld;
    private boolean completed;
    private boolean closed;

    private GhosttySessionBackend(TerminalOutput output, int columns, int rows, int cellWidth,
                                  int cellHeight, Integer transcriptRows, TerminalSessionClient client) {
        vt = new GhosttyVt(columns, rows, cellWidth, cellHeight);
        keyboardSupported = vt.keyboardSupported();
        this.output = output;
        this.session = output instanceof TerminalSession ? (TerminalSession) output : null;
        viewport = new GhosttyViewport(vt, this::writeMouseEvent);
        try {
            // Headless backends keep the legacy reply batch and parser-boundary OSC 52 scan.
            if (session != null) {
                vt.setClipboardHost(new GhosttyVt.ClipboardHost() {
                    @Override
                    public TerminalKittyClipboard.ReadResult readClipboard(int location, String[] mimes,
                            boolean list, String name, boolean granted, boolean canRemember) {
                        return session.readClipboardForKitty(location, mimes, list, name, granted,
                            canRemember);
                    }

                    @Override
                    public TerminalKittyClipboard.WriteResult writeClipboard(int location, String[] mimes,
                            byte[][] contents, String name, boolean granted, boolean canRemember) {
                        return session.writeClipboardForKitty(location, mimes, contents, name, granted,
                            canRemember);
                    }
                });
            }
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

    private void captureCurrentWorkingDirectory() {
        if (!vt.consumeWorkingDirectoryChanged()) return;
        currentWorkingDirectory = TerminalCurrentDirectory.parse(vt.workingDirectory());
    }

    private void captureProgress() {
        int[] value = vt.progress();
        progress = TerminalProgress.fromBridge(value[0], value[1], value[2] != 0);
    }

    private void addPendingNotification(TerminalNotification notification) {
        if (notification != null && pendingNotifications.size() < PENDING_NOTIFICATION_LIMIT)
            pendingNotifications.add(notification);
    }

    private void captureSemanticPrompts() {
        if (vt.consumeSemanticPromptReset()) {
            pendingSemanticPrompts.clear();
            semanticPromptReset = true;
        }
        int count = vt.semanticPromptCount();
        try {
            for (int i = 0; i < count; i++) {
                TerminalSemanticPrompt event = vt.semanticPrompt(i);
                if (event != null && pendingSemanticPrompts.size() < PENDING_SEMANTIC_PROMPT_LIMIT)
                    pendingSemanticPrompts.add(event);
            }
        } finally {
            if (count > 0) vt.clearSemanticPrompts();
        }
    }

    private void captureProgramStatus() {
        long generation = vt.programStatusGeneration();
        if (generation == programStatusGeneration) return;
        List<TerminalProgramStatus> snapshot = vt.programStatus();
        programStatusGeneration = generation;
        programStatus = snapshot;
    }

    private void captureNotifications() {
        if (vt.consumeNotificationReset()) {
            notificationAssembler.clear();
            notificationsReset = true;
        }
        int desktopCount = vt.notificationCount();
        try {
            for (int i = 0; i < desktopCount; i++) {
                String title = vt.notificationTitle(i);
                String body = vt.notificationBody(i);
                if (title != null && body != null)
                    addPendingNotification(new TerminalNotification("", "", title, body,
                        TerminalNotification.Urgency.NORMAL));
            }
        } finally {
            if (desktopCount > 0) vt.clearNotifications();
        }
        int osc99Count = vt.osc99Count();
        try {
            for (int i = 0; i < osc99Count; i++) {
                byte[] content = vt.osc99Notification(i);
                if (content == null) continue;
                GhosttyOscProtocol.Result<GhosttyOscProtocol.NotificationChunk> parsed =
                    GhosttyOscProtocol.parseNotification(content, 0, content.length);
                if (parsed.status != GhosttyOscProtocol.ParseStatus.OK) continue;
                addPendingNotification(notificationAssembler.add(parsed.value));
            }
        } finally {
            if (osc99Count > 0) vt.clearOsc99Notifications();
        }
    }

    private void addPendingClipboardRequest(TerminalClipboardCapture request) {
        if (request != null && pendingClipboardRequests.size() < PENDING_CLIPBOARD_LIMIT)
            pendingClipboardRequests.add(request);
    }

    private void captureClipboardRequests() {
        if (vt.consumeClipboardReset()) {
            pendingClipboardRequests.clear();
            clipboardReset = true;
        }
        int count = vt.clipboardRequestCount();
        try {
            for (int i = 0; i < count; i++) {
                byte[] content = vt.clipboardRequest(i);
                if (content == null) continue;
                GhosttyOscProtocol.Terminator terminator = vt.clipboardRequestBel(i)
                    ? GhosttyOscProtocol.Terminator.BEL : GhosttyOscProtocol.Terminator.ST;
                addPendingClipboardRequest(new TerminalClipboardCapture(content, terminator));
            }
        } finally {
            if (count > 0) vt.clearClipboardRequests();
        }
    }

    private static long nowMs() {
        return System.nanoTime() / 1_000_000L;
    }

    private GraphicsFrame prepareGraphicsLocked(long nowMs) {
        if (nowMs < 0) throw new IllegalArgumentException("nowMs must be non-negative");
        if (nowMs < lastGraphicsNowMs) nowMs = lastGraphicsNowMs;
        GraphicsFrame next = vt.prepareGraphics(nowMs);
        lastGraphicsNowMs = nowMs;
        return next;
    }

    private synchronized void capture() {
        renderHeld = vt.renderHeld();
        // Retain the latest readable copy of each, even if the other copy fails.
        try {
            SessionFrame nextFrame = new SessionFrame(vt.snapshot());
            GraphicsFrame nextGraphics = prepareGraphicsLocked(nowMs());
            frame = nextFrame;
            graphicsFrame = nextGraphics;
        } catch (RuntimeException | Error failure) {
            try {
                captureTitle();
            } catch (RuntimeException | Error titleFailure) {
                failure.addSuppressed(titleFailure);
            }
            throw failure;
        }
        captureTitle();
        captureCurrentWorkingDirectory();
        captureProgress();
        captureSemanticPrompts();
        captureProgramStatus();
        captureNotifications();
        captureClipboardRequests();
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

    @Override public int feedChunk(byte[] bytes, int offset, int length) {
        if (completed || closed) throw new IllegalStateException("Session backend is closed");
        int[] result;
        try {
            result = vt.feedChunked(bytes, offset, length);
        } catch (RuntimeException | Error failure) {
            try {
                refresh();
            } catch (RuntimeException | Error snapshotFailure) {
                failure.addSuppressed(snapshotFailure);
            }
            throw failure;
        }
        if (result[1] == GhosttyVt.FEED_STATUS_FATAL) {
            IllegalStateException failure =
                new IllegalStateException("VT reply overflow after input consumption");
            try {
                refresh();
            } catch (RuntimeException | Error snapshotFailure) {
                failure.addSuppressed(snapshotFailure);
            }
            throw failure;
        }
        if (result[0] > 0) refresh();
        return result[0];
    }

    @Override public void resize(int columns, int rows, int cellWidth, int cellHeight) {
        if (completed || closed) return;
        mutate(() -> vt.resize(columns, rows, cellWidth, cellHeight));
    }

    @Override public void reset() {
        if (completed || closed) return;
        synchronized (this) {
            notificationAssembler.clear();
            pendingNotifications.clear();
            notificationsReset = true;
            pendingClipboardRequests.clear();
            clipboardReset = true;
            pendingSemanticPrompts.clear();
            semanticPromptReset = true;
            programStatusGeneration = -1L;
            programStatus = Collections.emptyList();
            currentWorkingDirectory = null;
        }
        mutate(vt::reset);
    }

    @Override public void updateTerminalSessionClient(TerminalSessionClient client) { }

    @Override public synchronized void setColorScheme(boolean dark) {
        if (completed || closed) return;
        vt.setColorScheme(true, dark);
    }

    @Override public synchronized void setColors(int[] colors) {
        if (completed || closed) return;
        if (colors == null || colors.length != TextStyle.NUM_INDEXED_COLORS)
            throw new IllegalArgumentException("colors must have " + TextStyle.NUM_INDEXED_COLORS + " entries");
        int[] palette = new int[GhosttyVt.PALETTE_SIZE];
        System.arraycopy(colors, 0, palette, 0, palette.length);
        mutate(() -> {
            vt.setPalette(palette);
            vt.setColor(GhosttyVt.COLOR_FOREGROUND, colors[TextStyle.COLOR_INDEX_FOREGROUND]);
            vt.setColor(GhosttyVt.COLOR_BACKGROUND, colors[TextStyle.COLOR_INDEX_BACKGROUND]);
            vt.setColor(GhosttyVt.COLOR_CURSOR, colors[TextStyle.COLOR_INDEX_CURSOR]);
            vt.setSelectionColor(colors[TextStyle.COLOR_INDEX_SELECTION]);
        });
    }

    @Override public synchronized byte[] encodeColorScheme() {
        if (completed || closed) return null;
        return vt.encodeColorScheme();
    }

    @Override public synchronized byte[] encodeFocus(boolean gained) {
        if (completed || closed) return null;
        return vt.encodeFocus(gained);
    }

    @Override public synchronized void setResizeWindowEnabled(boolean enabled) {
        if (completed || closed) return;
        vt.setResizeWindowEnabled(enabled);
    }

    @Override public synchronized int[] takeResizeRequest() {
        if (completed || closed) return null;
        return vt.takeResizeRequest();
    }

    @Override public synchronized void setTerminfoName(String name) {
        if (completed || closed) return;
        vt.setTerminfoName(name);
    }

    @Override public synchronized void setXtversion(String identity) {
        if (completed || closed) return;
        vt.setXtversion(identity);
    }

    @Override public synchronized void setCursorDefaults(int style, boolean blink) {
        if (completed || closed) return;
        vt.setCursorDefaults(style, blink);
    }

    @Override public synchronized List<TerminalSemanticPrompt> takeSemanticPrompts() {
        if (pendingSemanticPrompts.isEmpty()) return Collections.emptyList();
        List<TerminalSemanticPrompt> copy = new ArrayList<>(pendingSemanticPrompts);
        pendingSemanticPrompts.clear();
        return copy;
    }

    @Override public synchronized boolean takeSemanticPromptReset() {
        boolean reset = semanticPromptReset;
        semanticPromptReset = false;
        return reset;
    }

    @Override public synchronized List<TerminalProgramStatus> getProgramStatusRecords() {
        return programStatus;
    }

    @Override public String getTitle() { return title; }
    @Override public synchronized String getCurrentWorkingDirectory() { return currentWorkingDirectory; }
    @Override public TerminalProgress getProgress() { return progress; }
    @Override public boolean isRenderHeld() { return renderHeld && !completed && !closed; }
    @Override public synchronized List<TerminalNotification> takeNotifications() {
        if (pendingNotifications.isEmpty()) return Collections.emptyList();
        List<TerminalNotification> copy = new ArrayList<>(pendingNotifications);
        pendingNotifications.clear();
        return copy;
    }
    @Override public synchronized boolean takeNotificationsReset() {
        boolean reset = notificationsReset;
        notificationsReset = false;
        return reset;
    }
    @Override public synchronized List<TerminalClipboardCapture> takeClipboardRequests() {
        if (pendingClipboardRequests.isEmpty()) return Collections.emptyList();
        List<TerminalClipboardCapture> copy = new ArrayList<>(pendingClipboardRequests);
        pendingClipboardRequests.clear();
        return copy;
    }
    @Override public synchronized boolean takeClipboardReset() {
        boolean reset = clipboardReset;
        clipboardReset = false;
        return reset;
    }
    @Override public boolean supportsKeyEncoding() { return keyboardSupported; }
    @Override public byte[] encodeKey(TerminalKeyEvent event) {
        if (event == null) throw new IllegalArgumentException("event == null");
        if (!keyboardSupported) return null;
        if (completed || closed) return new byte[0];
        return vt.encodeKey(event);
    }
    private void writeMouseEvent(byte[] data, int offset, int count) {
        if (completed || closed || output == null) return;
        output.write(data, offset, count);
    }

    @Override public boolean pasteText(String text) {
        if (completed || closed || text == null) return false;
        return vt.pasteText(text);
    }
    @Override public boolean pasteImage(byte[] imagePng) {
        if (completed || closed || TerminalPaste.exceedsImageLimit(imagePng)) return false;
        return vt.pasteImage(imagePng);
    }
    @Override public TerminalViewport getViewport() { return viewport; }
    @Override public SessionFrame getFrame() { return frame; }
    @Override public TerminalGraphics getGraphics() { return this; }

    /** Latest bounded graphics copy; retained after completion or close. */
    @Override public synchronized GraphicsFrame getGraphicsFrame() { return graphicsFrame; }

    /**
     * Refresh graphics on the session clock, e.g. for an animation timer.
     * Retains the last frame after completion or close.
     */
    @Override public synchronized GraphicsFrame prepareGraphics(long nowMs) {
        if (completed || closed) return graphicsFrame;
        graphicsFrame = prepareGraphicsLocked(nowMs);
        return graphicsFrame;
    }

    /** Lazy generation-checked pixel source; returns null after close. */
    @Override public ImageSource getImageSource() { return imageSource; }

    private synchronized ImagePixels fetchGraphicsImage(int protocol, long imageId,
                                                        long generation, int maxBytes) {
        if (closed || protocol != ImagePlacement.PROTOCOL_KITTY) return null;
        return vt.fetchImage(protocol, imageId, generation, maxBytes);
    }

    @Override public synchronized byte[] drainReplies() { return drainReplies(65536); }

    @Override public synchronized byte[] drainReplies(int maxBytes) {
        if (closed) return new byte[0];
        if (maxBytes < 0) throw new IllegalArgumentException("maxBytes < 0");
        if (maxBytes == 0) return new byte[0];
        return vt.drainReplies(maxBytes);
    }

    @Override public void complete(int exitStatus) {
        if (completed || closed) return;
        try {
            byte[] text = SessionBackend.completionText(exitStatus);
            feed(text, text.length);
        } finally {
            completed = true;
            renderHeld = false;
            progress = TerminalProgress.NONE;
            synchronized (this) {
                notificationAssembler.clear();
                pendingNotifications.clear();
                pendingClipboardRequests.clear();
                pendingSemanticPrompts.clear();
                semanticPromptReset = false;
                programStatus = Collections.emptyList();
                programStatusGeneration = -1L;
                currentWorkingDirectory = null;
            }
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        // Keep the display readable after the native handle is released.
        viewport.freeze();
        closed = true;
        renderHeld = false;
        progress = TerminalProgress.NONE;
        notificationAssembler.clear();
        pendingNotifications.clear();
        notificationsReset = false;
        pendingClipboardRequests.clear();
        clipboardReset = false;
        pendingSemanticPrompts.clear();
        semanticPromptReset = false;
        programStatus = Collections.emptyList();
        programStatusGeneration = -1L;
        currentWorkingDirectory = null;
        vt.close();
    }
}
