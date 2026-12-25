package com.termux.terminal;

import com.termux.terminal.graphics.GraphicsFrame;
import com.termux.terminal.graphics.ImageFormat;
import com.termux.terminal.graphics.ImagePixels;
import com.termux.terminal.graphics.ImagePlacement;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Native VT owner. A handle must never escape the lock protecting close().
 * Drain replies after construction and each mutation. A mutation reporting failure
 * may already have consumed input or changed state; never replay it.
 */
final class GhosttyVt extends GhosttyViewportSource implements AutoCloseable {
    static {
        System.loadLibrary("termux-ghostty");
    }

    /** Triggers the static initializer that loads the native library. */
    static void ensureLibraryLoaded() { }
    static final int STATE_COLUMNS = 0;
    static final int STATE_ROWS = 1;
    static final int STATE_HISTORY_ROWS = 2;
    static final int STATE_VIEWPORT_TOP_ROW = 3;
    static final int STATE_CURSOR_COL = 4;
    static final int STATE_CURSOR_ROW = 5;
    static final int STATE_CURSOR_STYLE = 6;
    static final int STATE_SCROLL_COUNTER = 7;
    static final int STATE_FOREGROUND = 8;
    static final int STATE_BACKGROUND = 9;
    static final int STATE_CURSOR_COLOR = 10;
    static final int STATE_FLAGS = 11;
    static final int STATE_WORD_COUNT = 12;

    static final int STATE_CURSOR_VISIBLE = 1 << 0;
    static final int STATE_ALTERNATE_SCREEN = 1 << 1;
    static final int STATE_REVERSE_VIDEO = 1 << 2;
    static final int STATE_MOUSE_TRACKING = 1 << 3;
    static final int STATE_CURSOR_KEYS_APP = 1 << 4;
    static final int STATE_KEYPAD_APP = 1 << 5;
    static final int STATE_BRACKETED_PASTE = 1 << 6;
    static final int STATE_CURSOR_BLINKING = 1 << 7;
    static final int STATE_VIEWPORT_ACTIVE = 1 << 8;
    static final int STATE_FOREGROUND_SET = 1 << 9;
    static final int STATE_BACKGROUND_SET = 1 << 10;
    static final int STATE_CURSOR_COLOR_SET = 1 << 11;

    static final int EVENT_BELL = 1 << 0;
    static final int EVENT_COLORS = 1 << 1;
    static final int EVENT_CURSOR = 1 << 2;

    static final int COLOR_FOREGROUND = 0;
    static final int COLOR_BACKGROUND = 1;
    static final int COLOR_CURSOR = 2;

    static final int MODE_FOCUS_EVENT = 1004;
    static final int MODE_SYNCHRONIZED_OUTPUT = 2026;
    static final int MODE_REPORT_COLOR_SCHEME = 2031;
    static final int MODE_IN_BAND_SIZE_REPORTS = 2048;
    static final int MODE_KITTY_PASTE_EVENTS = 5522;

    static final int MOUSE_SHIFT_CAPTURE_UNSET = 0;
    static final int MOUSE_SHIFT_CAPTURE_FALSE = 1;
    static final int MOUSE_SHIFT_CAPTURE_TRUE = 2;
    static final int MOUSE_STATE_WORD_COUNT = 2;

    static final int MOUSE_ACTION_PRESS = 0;
    static final int MOUSE_ACTION_RELEASE = 1;
    static final int MOUSE_ACTION_MOTION = 2;

    static final int MOUSE_BUTTON_UNKNOWN = 0;
    static final int MOUSE_BUTTON_LEFT = 1;
    static final int MOUSE_BUTTON_RIGHT = 2;
    static final int MOUSE_BUTTON_MIDDLE = 3;
    static final int MOUSE_BUTTON_FOUR = 4;
    static final int MOUSE_BUTTON_FIVE = 5;
    static final int MOUSE_BUTTON_SIX = 6;
    static final int MOUSE_BUTTON_SEVEN = 7;
    static final int MOUSE_BUTTON_EIGHT = 8;
    static final int MOUSE_BUTTON_NINE = 9;
    static final int MOUSE_BUTTON_TEN = 10;
    static final int MOUSE_BUTTON_ELEVEN = 11;

    static final int NOTIFICATION_TITLE = 0;
    static final int NOTIFICATION_BODY = 1;
    static final int PROGRESS_WORD_COUNT = 3;
    static final int RESIZE_REQUEST_WORD_COUNT = 2;
    static final int PROGRESS_STATE_REMOVE = 0;
    static final int PROGRESS_STATE_SET = 1;
    static final int PROGRESS_STATE_ERROR = 2;
    static final int PROGRESS_STATE_INDETERMINATE = 3;
    static final int PROGRESS_STATE_PAUSE = 4;

    static final int CURSOR_STYLE_BLOCK = 0;
    static final int CURSOR_STYLE_UNDERLINE = 1;
    static final int CURSOR_STYLE_BAR = 2;
    static final int XTVERSION_LIMIT = 128;

    static final int PALETTE_SIZE = 256;
    static final int ROW_HEADER = 6;
    static final int ROW_CELL = 5;

    private static final int GRAPHICS_FRAME_HEADER = 4;
    private static final int GRAPHICS_PLACEMENT_FIELDS = 19;
    private static final int DRAIN_MAX = 65536;

    static final int FEED_STATUS_OK = 0;
    static final int FEED_STATUS_PAUSED = 1;
    static final int FEED_STATUS_FATAL = 2;

    interface ClipboardHost {
        TerminalKittyClipboard.ReadResult readClipboard(int location, String[] mimes, boolean list,
                                                        String name, boolean granted,
                                                        boolean canRemember);
        TerminalKittyClipboard.WriteResult writeClipboard(int location, String[] mimes,
                                                          byte[][] contents, String name,
                                                          boolean granted, boolean canRemember);
    }

    private long handle;
    private boolean streamMode;
    private ClipboardHost clipboardHost;
    private int selectionColor;

    GhosttyVt(int cols, int rows) {
        this(cols, rows, 8, 16);
    }

    GhosttyVt(int cols, int rows, int cellWidth, int cellHeight) {
        checkSize(cols, rows, cellWidth, cellHeight);
        handle = nativeCreate(cols, rows, cellWidth, cellHeight);
        if (handle == 0) throw new IllegalStateException("Cannot create Ghostty VT");
    }

    private static void checkSize(int cols, int rows) {
        if (cols < 1 || cols > 512 || rows < 1 || rows > 512)
            throw new IllegalArgumentException("Grid dimensions must be 1..512");
    }

    private static void checkSize(int cols, int rows, int cellWidth, int cellHeight) {
        checkSize(cols, rows);
        if (cellWidth < 1 || cellHeight < 1 || cellWidth > Integer.MAX_VALUE / cols ||
            cellHeight > Integer.MAX_VALUE / rows)
            throw new IllegalArgumentException("Invalid cell pixel dimensions");
    }

    private long requireOpen() {
        if (handle == 0) throw new IllegalStateException("VT is closed");
        return handle;
    }

    synchronized void feed(byte[] bytes, int offset, int length) {
        long vt = requireOpen();
        if (offset < 0 || length < 0 || offset > bytes.length - length)
            throw new IndexOutOfBoundsException();
        if (length > 65536) throw new IllegalArgumentException("Feed exceeds 64 KiB");
        if (length > 0 && !nativeFeed(vt, bytes, offset, length))
            throw new IllegalStateException("VT reply buffer overflow after input consumption");
    }

    /**
     * Feed up to length bytes, pausing before input whose replies do not fit.
     * Returns {consumed, status}; consumed bytes must never be replayed.
     */
    synchronized int[] feedChunked(byte[] bytes, int offset, int length) {
        long vt = requireOpen();
        if (offset < 0 || length < 0 || offset > bytes.length - length)
            throw new IndexOutOfBoundsException();
        if (length > 65536) throw new IllegalArgumentException("Feed exceeds 64 KiB");
        if (length == 0) return new int[]{0, FEED_STATUS_OK};
        int[] result = nativeFeedChunked(vt, bytes, offset, length);
        if (result == null || result.length != 2)
            throw new IllegalStateException("VT chunked feed failed");
        streamMode = true;
        return result;
    }

    synchronized void resize(int cols, int rows) {
        resize(cols, rows, 8, 16);
    }

    synchronized void resize(int cols, int rows, int cellWidth, int cellHeight) {
        long vt = requireOpen();
        checkSize(cols, rows, cellWidth, cellHeight);
        if (!nativeResize(vt, cols, rows, cellWidth, cellHeight))
            throw new IllegalStateException("VT resize failed or reply buffer overflow after mutation");
    }

    /** Drop partial input too, retaining geometry and queued replies. In-stream RIS is separate. */
    synchronized void reset() {
        if (!nativeReset(requireOpen()))
            throw new IllegalStateException("Cannot reset Ghostty VT; previous terminal retained");
    }

    synchronized String title() {
        return metadata(0);
    }

    /** Raw OSC 7 / OSC 1337 CurrentDir payload, not a decoded or trusted local path. */
    synchronized String workingDirectory() {
        return metadata(1);
    }

    private String metadata(int field) {
        byte[] bytes = nativeMetadata(requireOpen(), field);
        if (bytes == null) throw new IllegalStateException("VT metadata copy failed");
        // Decode standard UTF-8 (not JNI modified UTF-8), replacing malformed or truncated input.
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /** True once per title change or RIS reset; explicit reset also counts if cleared. */
    synchronized boolean consumeTitleChanged() {
        return nativeConsumeMetadataChanged(requireOpen(), 0);
    }

    synchronized boolean consumeWorkingDirectoryChanged() {
        return nativeConsumeMetadataChanged(requireOpen(), 1);
    }

    synchronized int notificationCount() {
        return nativeNotificationCount(requireOpen());
    }

    /** Title of a queued OSC 9/777 notification, or null when out of range. */
    synchronized String notificationTitle(int index) {
        return notificationText(index, NOTIFICATION_TITLE);
    }

    /** Body of a queued OSC 9/777 notification, or null when out of range. */
    synchronized String notificationBody(int index) {
        return notificationText(index, NOTIFICATION_BODY);
    }

    private String notificationText(int index, int field) {
        long vt = requireOpen();
        if (index < 0) return null;
        byte[] bytes = nativeNotification(vt, index, field);
        if (bytes == null) return null;
        return new String(bytes, StandardCharsets.UTF_8);
    }

    synchronized void clearNotifications() {
        nativeClearNotifications(requireOpen());
    }

    synchronized int osc99Count() {
        return nativeOsc99Count(requireOpen());
    }

    /** Raw OSC 99 content ("99;...") of a queued sequence, or null when out of range. */
    synchronized byte[] osc99Notification(int index) {
        long vt = requireOpen();
        if (index < 0) return null;
        return nativeOsc99Notification(vt, index);
    }

    synchronized void clearOsc99Notifications() {
        nativeClearOsc99Notifications(requireOpen());
    }

    /** True once after an in-stream RIS cleared notifications or partial OSC 99 state. */
    synchronized boolean consumeNotificationReset() {
        return nativeConsumeNotificationReset(requireOpen());
    }

    /** Install the synchronous clipboard policy host used by OSC 52 and 5522. */
    synchronized void setClipboardHost(ClipboardHost host) {
        if (host == null) throw new IllegalArgumentException("host == null");
        long vt = requireOpen();
        clipboardHost = host;
        if (!nativeSetClipboardHost(vt, this)) {
            clipboardHost = null;
            throw new IllegalStateException("VT clipboard host installation failed");
        }
    }

    /** Paste UTF-8 clipboard text; replies are queued for the session to drain. */
    synchronized boolean pasteText(String text) {
        long vt = requireOpen();
        if (text == null) return false;
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 65536) return false;
        // Native paste always ensures stream reply mode before emitting anything.
        streamMode = true;
        int result = nativePaste(vt, bytes, bytes.length);
        return result == 0 || result == 1;
    }

    /** Paste bounded raw PNG; mode 5522 events list image/png and defer data to the follow-up read. */
    synchronized boolean pasteImage(byte[] imagePng) {
        long vt = requireOpen();
        if (TerminalPaste.exceedsImageLimit(imagePng)) return false;
        // Native paste always ensures stream reply mode before emitting anything.
        streamMode = true;
        int result = nativePasteImage(vt, imagePng, imagePng.length);
        return result == 0 || result == 1;
    }

    private byte[] onNativeClipboardRead(int location, byte[][] rawMimes, boolean list,
                                         byte[] name, boolean granted, boolean canRemember) {
        String[] mimes = new String[rawMimes == null ? 0 : rawMimes.length];
        for (int i = 0; i < mimes.length; i++) {
            String mime = TerminalKittyClipboard.decodeMime(rawMimes[i]);
            mimes[i] = mime == null ? "" : mime;
        }
        String programName = name == null ? "" : new String(name, StandardCharsets.UTF_8);
        TerminalKittyClipboard.ReadResult result = clipboardHost == null
            ? TerminalKittyClipboard.ReadResult.denied()
            : clipboardHost.readClipboard(location, mimes, list, programName, granted, canRemember);
        return encodeReadReply(result);
    }

    /**
     * Native reply layout: status, flags (remember/text/image), big-endian u32
     * text length, UTF-8 text, raw PNG image.
     */
    private static byte[] encodeReadReply(TerminalKittyClipboard.ReadResult result) {
        if (result == null) result = TerminalKittyClipboard.ReadResult.denied();
        byte[] text = result.text == null ? new byte[0]
            : result.text.getBytes(StandardCharsets.UTF_8);
        byte[] image = result.imagePng == null ? new byte[0] : result.imagePng;
        if (text.length > 65536 || image.length > TerminalPaste.MAX_IMAGE_BYTES)
            return encodeReadReply(TerminalKittyClipboard.ReadResult.denied());
        byte[] reply = new byte[6 + text.length + image.length];
        reply[0] = (byte) result.status;
        reply[1] = (byte) ((result.remember ? 1 : 0) | (result.available ? 2 : 0)
            | (result.imageAvailable ? 4 : 0));
        reply[2] = (byte) (text.length >>> 24);
        reply[3] = (byte) (text.length >>> 16);
        reply[4] = (byte) (text.length >>> 8);
        reply[5] = (byte) text.length;
        System.arraycopy(text, 0, reply, 6, text.length);
        System.arraycopy(image, 0, reply, 6 + text.length, image.length);
        return reply;
    }

    private int onNativeClipboardWrite(int location, byte[][] rawMimes, byte[][] contents,
                                       byte[] name, boolean granted, boolean canRemember) {
        String[] mimes = new String[rawMimes == null ? 0 : rawMimes.length];
        for (int i = 0; i < mimes.length; i++) {
            String mime = TerminalKittyClipboard.decodeMime(rawMimes[i]);
            mimes[i] = mime == null ? "" : mime;
        }
        String programName = name == null ? "" : new String(name, StandardCharsets.UTF_8);
        TerminalKittyClipboard.WriteResult result = clipboardHost == null
            ? TerminalKittyClipboard.WriteResult.denied()
            : clipboardHost.writeClipboard(location, mimes, contents, programName, granted,
                canRemember);
        return (result.status & 0xff) | (result.remember ? 0x100 : 0);
    }

    synchronized int clipboardRequestCount() {
        return nativeClipboardRequestCount(requireOpen());
    }

    /** Raw OSC 52 content ("52;...") of a queued request, or null when out of range. */
    synchronized byte[] clipboardRequest(int index) {
        long vt = requireOpen();
        if (index < 0) return null;
        return nativeClipboardRequest(vt, index);
    }

    /** True when the queued request was terminated with BEL, false for ST, null-safe false invalid. */
    synchronized boolean clipboardRequestBel(int index) {
        return nativeClipboardRequestBel(requireOpen(), index) > 0;
    }

    synchronized void clearClipboardRequests() {
        nativeClearClipboardRequests(requireOpen());
    }

    /** True once after an in-stream RIS cleared queued or partial OSC 52 state. */
    synchronized boolean consumeClipboardReset() {
        return nativeConsumeClipboardReset(requireOpen());
    }

    /** Current {pointer shape, shift capture} from OSC 22 and XTSHIFTESCAPE. */
    synchronized int[] mouseState() {
        int[] value = nativeMouseState(requireOpen());
        if (value == null || value.length != MOUSE_STATE_WORD_COUNT)
            throw new IllegalStateException("VT mouse state copy failed");
        return value;
    }

    /** Latest OSC 9;4 progress as {state, percent, valid ? 1 : 0}; state uses PROGRESS_STATE_*. */
    synchronized int[] progress() {
        int[] value = nativeProgress(requireOpen());
        if (value == null || value.length != PROGRESS_WORD_COUNT)
            throw new IllegalStateException("VT progress copy failed");
        return value;
    }

    synchronized boolean renderHeld() {
        return nativeRenderHeld(requireOpen());
    }

    /** Current DEC private mode value; throws for an unknown mode. */
    synchronized boolean mode(int mode) {
        int value = nativeMode(requireOpen(), mode);
        if (value < 0) throw new IllegalArgumentException("Unknown or unsupported VT mode");
        return value != 0;
    }

    synchronized void setColorScheme(boolean valid, boolean dark) {
        if (!nativeSetColorScheme(requireOpen(), valid, dark))
            throw new IllegalStateException("VT color scheme update failed");
    }

    /** Encodes CSI I/O when focus reporting (mode 1004) is enabled, else null. */
    synchronized byte[] encodeFocus(boolean gained) {
        return nativeEncodeFocus(requireOpen(), gained);
    }

    /** Encodes CSI ? 997;1/2 n when mode 2031 is enabled and a scheme is set, else null. */
    synchronized byte[] encodeColorScheme() {
        return nativeEncodeColorScheme(requireOpen());
    }

    synchronized void setResizeWindowEnabled(boolean enabled) {
        if (!nativeSetResizeWindowEnabled(requireOpen(), enabled))
            throw new IllegalStateException("VT resize window state update failed");
    }

    /** Latest pending resize request as effective {rows, columns}, or null. */
    synchronized int[] takeResizeRequest() {
        int[] request = nativeTakeResizeRequest(requireOpen());
        if (request != null && request.length != RESIZE_REQUEST_WORD_COUNT)
            throw new IllegalStateException("VT resize request copy failed");
        return request;
    }

    /** Configures the XTGETTCAP TN terminfo name; null or empty clears it. */
    synchronized void setTerminfoName(String name) {
        byte[] bytes = name == null || name.isEmpty()
            ? null : name.getBytes(StandardCharsets.UTF_8);
        if (bytes != null && bytes.length > 128)
            throw new IllegalArgumentException("Terminfo name exceeds 128 bytes");
        if (!nativeSetTerminfoName(requireOpen(), bytes))
            throw new IllegalStateException("VT terminfo name update failed");
    }

    /** Configures the XTVERSION identity reply; null or empty keeps the fixed Termux identity. */
    synchronized void setXtversion(String identity) {
        byte[] bytes = identity == null || identity.isEmpty()
            ? null : identity.getBytes(StandardCharsets.US_ASCII);
        if (bytes != null && bytes.length > XTVERSION_LIMIT)
            throw new IllegalArgumentException("XTVERSION identity exceeds 128 bytes");
        if (!nativeSetXtversion(requireOpen(), bytes))
            throw new IllegalStateException("VT XTVERSION update failed");
    }

    /** Configures the DECSCUSR default cursor style and blink. */
    synchronized void setCursorDefaults(int style, boolean blink) {
        if (style < CURSOR_STYLE_BLOCK || style > CURSOR_STYLE_BAR)
            throw new IllegalArgumentException("Invalid cursor style");
        if (!nativeSetCursorDefaults(requireOpen(), style, blink))
            throw new IllegalStateException("VT cursor defaults update failed");
    }

    synchronized int semanticPromptCount() {
        return nativeSemanticPromptCount(requireOpen());
    }

    /** Queued OSC 133 event, or null when out of range or malformed. */
    synchronized TerminalSemanticPrompt semanticPrompt(int index) {
        long vt = requireOpen();
        if (index < 0) return null;
        return TerminalSemanticPrompt.fromBridge(nativeSemanticPrompt(vt, index));
    }

    synchronized void clearSemanticPrompts() {
        nativeClearSemanticPrompts(requireOpen());
    }

    /** True once after an in-stream RIS cleared pending prompt state. */
    synchronized boolean consumeSemanticPromptReset() {
        return nativeConsumeSemanticPromptReset(requireOpen());
    }

    synchronized long programStatusGeneration() {
        return nativeProgramStatusGeneration(requireOpen());
    }

    /** Current bounded OSC 7501 records with inherited app names resolved. */
    synchronized List<TerminalProgramStatus> programStatus() {
        byte[] snapshot = nativeProgramStatusSnapshot(requireOpen());
        if (snapshot == null) throw new IllegalStateException("VT program status snapshot failed");
        return TerminalProgramStatus.decodeSnapshot(snapshot);
    }

    /** Effective foreground, background, cursor, then 256 palette entries; -1 when unset. */
    public synchronized int[] colors() {
        int[] colors = nativeColors(requireOpen());
        if (colors == null) throw new IllegalStateException("VT color snapshot failed");
        return colors;
    }

    @Override
    synchronized int selectionColor() {
        return selectionColor;
    }

    synchronized void setSelectionColor(int argb) {
        selectionColor = argb;
    }

    /** URI at a visible cell, or null when the cell has no link or is out of bounds. */
    public synchronized String hyperlink(int x, int y) {
        byte[] bytes = nativeHyperlink(requireOpen(), x, y);
        if (bytes == null || bytes.length == 0) return null;
        return new String(bytes, StandardCharsets.UTF_8);
    }

    synchronized int[] snapshot() {
        int[] words = nativeSnapshot(requireOpen());
        if (words == null) throw new IllegalStateException("VT snapshot failed or exceeded limit");
        return words;
    }

    public synchronized int[] state() {
        int[] words = nativeState(requireOpen());
        if (words == null || words.length != STATE_WORD_COUNT)
            throw new IllegalStateException("VT state copy failed");
        return words;
    }

    public synchronized int[] copyRow(int externalRow) {
        int[] words = nativeCopyRow(requireOpen(), externalRow);
        if (words == null)
            throw new IllegalStateException("VT row copy failed or row out of range");
        return words;
    }

    synchronized int[] palette() {
        int[] palette = nativeCopyPalette(requireOpen());
        if (palette == null || palette.length != PALETTE_SIZE)
            throw new IllegalStateException("VT palette copy failed");
        return palette;
    }

    synchronized void setPalette(int[] palette) {
        requireOpen();
        if (palette == null || palette.length != PALETTE_SIZE)
            throw new IllegalArgumentException("Palette must have 256 entries");
        if (!nativeSetPalette(handle, palette))
            throw new IllegalStateException("VT palette update failed");
    }

    synchronized void resetPalette() {
        if (!nativeResetPalette(requireOpen()))
            throw new IllegalStateException("VT palette reset failed");
    }

    synchronized void setColor(int slot, int argb) {
        if (slot < COLOR_FOREGROUND || slot > COLOR_CURSOR)
            throw new IllegalArgumentException("Invalid color slot");
        if (!nativeSetColor(requireOpen(), slot, argb))
            throw new IllegalStateException("VT color update failed");
    }

    synchronized void resetColor(int slot) {
        if (slot < COLOR_FOREGROUND || slot > COLOR_CURSOR)
            throw new IllegalArgumentException("Invalid color slot");
        if (!nativeResetColor(requireOpen(), slot))
            throw new IllegalStateException("VT color reset failed");
    }

    synchronized void scrollViewport(int deltaRows) {
        if (!nativeScrollViewport(requireOpen(), deltaRows))
            throw new IllegalStateException("VT viewport scroll failed");
    }

    public synchronized void setViewportRow(int row) {
        if (row < 0) throw new IllegalArgumentException("Viewport row must be non-negative");
        if (!nativeSetViewportRow(requireOpen(), row))
            throw new IllegalStateException("VT viewport row update failed");
    }

    public synchronized void clearScrollCounter() {
        nativeClearScrollCounter(requireOpen());
    }

    synchronized int takeEvents() {
        return nativeTakeEvents(requireOpen());
    }

    synchronized byte[] drainReplies() {
        return drainReplies(DRAIN_MAX);
    }

    /**
     * Drain at most maxBytes pending replies in order. Legacy feeds drain the
     * complete bounded 4 KiB batch; chunked feeds leave the remainder queued.
     */
    synchronized byte[] drainReplies(int maxBytes) {
        long vt = requireOpen();
        if (maxBytes < 0) throw new IllegalArgumentException("maxBytes < 0");
        if (maxBytes == 0) return new byte[0];
        byte[] replies = streamMode
            ? nativeDrainStream(vt, maxBytes)
            : nativeDrain(vt);
        if (replies == null) throw new IllegalStateException("VT reply allocation failed");
        return replies;
    }

    /**
     * Tick animations, refresh render state and copy all Kitty placements. The
     * returned frame is an immutable bounded copy; native frame memory is released
     * before returning.
     */
    synchronized GraphicsFrame prepareGraphics(long nowMs) {
        if (nowMs < 0) throw new IllegalArgumentException("nowMs must be non-negative");
        long frame = nativeGraphicsPrepare(requireOpen(), nowMs);
        if (frame == 0) throw new IllegalStateException("VT graphics preparation failed");
        try {
            long[] words = nativeGraphicsFrameCopy(frame);
            if (words == null) throw new IllegalStateException("VT graphics frame copy failed");
            return decodeGraphicsFrame(words);
        } finally {
            nativeGraphicsFrameFree(frame);
        }
    }

    private static GraphicsFrame decodeGraphicsFrame(long[] words) {
        if (words == null || words.length < GRAPHICS_FRAME_HEADER)
            throw new IllegalStateException("VT graphics frame too short");
        long count = words[3];
        if (count < 0 || count > GraphicsFrame.MAX_PLACEMENTS ||
            words.length != GRAPHICS_FRAME_HEADER + count * GRAPHICS_PLACEMENT_FIELDS)
            throw new IllegalStateException("Invalid VT graphics placement count");
        ImagePlacement[] placements = new ImagePlacement[(int)count];
        for (int i = 0; i < count; i++) {
            int o = GRAPHICS_FRAME_HEADER + i * GRAPHICS_PLACEMENT_FIELDS;
            ImagePlacement.KittyKind kind;
            switch ((int)words[o + 18]) {
                case 0: kind = ImagePlacement.KittyKind.VIRTUAL; break;
                case 1: kind = ImagePlacement.KittyKind.RELATIVE; break;
                case 2: kind = ImagePlacement.KittyKind.FIXED; break;
                default: throw new IllegalStateException("Invalid VT kitty placement kind");
            }
            try {
                placements[i] = new ImagePlacement(
                    (int)words[o], words[o + 1], words[o + 2],
                    (int)words[o + 3], (int)words[o + 4],
                    (int)words[o + 5], (int)words[o + 6],
                    words[o + 7], words[o + 8], words[o + 9], words[o + 10],
                    words[o + 11], words[o + 12], words[o + 13], words[o + 14],
                    words[o + 15], words[o + 16], words[o + 17], kind);
            } catch (IllegalArgumentException invalid) {
                throw new IllegalStateException("Invalid VT graphics placement", invalid);
            }
        }
        return new GraphicsFrame(words[0], words[1], words[2], placements);
    }

    /**
     * Copy pixels for an exact image generation. Returns null when the
     * generation is stale, the protocol is unsupported or the byte cap is exceeded.
     */
    synchronized ImagePixels fetchImage(int protocol, long imageId, long generation, int maxBytes) {
        long vt = requireOpen();
        if (maxBytes < 0) throw new IllegalArgumentException("maxBytes must be non-negative");
        if (protocol != ImagePlacement.PROTOCOL_KITTY || imageId < 0 ||
            imageId > ImagePlacement.MAX_UINT32 || generation == 0)
            return null;
        long pixels = nativeGraphicsFetchImage(vt, imageId, generation, maxBytes);
        if (pixels == 0) return null;
        try {
            long[] info = nativeGraphicsPixelsInfo(pixels);
            if (info == null || info.length != 5)
                throw new IllegalStateException("VT graphics pixels info failed");
            long width = info[0], height = info[1], length = info[4];
            ImageFormat format = ImageFormat.fromNativeValue((int)info[2]);
            if (format == null || width < 1 || height < 1 ||
                width > ImagePixels.MAX_DIMENSION || height > ImagePixels.MAX_DIMENSION ||
                info[3] != generation)
                return null;
            long expected = width * height * format.getBytesPerPixel();
            if (expected > ImagePixels.MAX_DATA_BYTES || expected != length) return null;
            byte[] bytes = nativeGraphicsPixelsCopy(pixels);
            if (bytes == null || bytes.length != expected) return null;
            return new ImagePixels((int)width, (int)height, format, bytes);
        } finally {
            nativeGraphicsPixelsFree(pixels);
        }
    }

    synchronized boolean keyboardSupported() {
        return nativeKeyboardSupported(requireOpen());
    }

    /**
     * Encode one mouse event using the VT's current modes. Returns null when
     * the encoder is unavailable or rejected the input, and an empty array when
     * the event produces no output. Column and row are one-based and clamped.
     */
    public synchronized byte[] encodeMouse(int action, int button, int mods, int column, int row) {
        if (action < MOUSE_ACTION_PRESS || action > MOUSE_ACTION_MOTION ||
            button < MOUSE_BUTTON_UNKNOWN || button > MOUSE_BUTTON_ELEVEN ||
            mods < 0 || mods > TerminalKeyEvent.MOD_MASK)
            return null;
        return nativeEncodeMouse(requireOpen(), action, button, mods, column, row);
    }

    /**
     * Encode one event using the VT's current modes. Returns null when the
     * encoder is unavailable or rejected the input, and an empty array when
     * the event produces no output.
     */
    synchronized byte[] encodeKey(TerminalKeyEvent event) {
        long vt = requireOpen();
        if (event == null) throw new IllegalArgumentException("event == null");
        if (!nativeKeyboardSupported(vt)) return null;
        int action;
        switch (event.action) {
            case PRESS: action = 1; break;
            case REPEAT: action = 2; break;
            case RELEASE: action = 0; break;
            default: throw new IllegalArgumentException("Unknown key action");
        }
        return nativeEncodeKey(vt, event.key.ordinal(), action, event.mods,
            event.consumedMods, event.getUtf8(), event.unshiftedCodepoint, event.composing);
    }

    @Override
    public synchronized void close() {
        if (handle != 0) {
            nativeDestroy(handle);
            handle = 0;
        }
        clipboardHost = null;
    }

    private static native long nativeCreate(int cols, int rows, int cellWidth, int cellHeight);
    private static native boolean nativeFeed(long handle, byte[] bytes, int offset, int length);
    private static native int[] nativeFeedChunked(long handle, byte[] bytes, int offset, int length);
    private static native boolean nativeResize(long handle, int cols, int rows, int cellWidth, int cellHeight);
    private static native boolean nativeReset(long handle);
    private static native long nativeGraphicsPrepare(long handle, long nowMs);
    private static native long[] nativeGraphicsFrameCopy(long frame);
    private static native void nativeGraphicsFrameFree(long frame);
    private static native long nativeGraphicsFetchImage(long handle, long imageId, long generation, int maxBytes);
    private static native long[] nativeGraphicsPixelsInfo(long pixels);
    private static native byte[] nativeGraphicsPixelsCopy(long pixels);
    private static native void nativeGraphicsPixelsFree(long pixels);
    private static native byte[] nativeMetadata(long handle, int field);
    private static native boolean nativeConsumeMetadataChanged(long handle, int field);
    private static native int[] nativeColors(long handle);
    private static native byte[] nativeHyperlink(long handle, int x, int y);
    private static native int[] nativeSnapshot(long handle);
    private static native byte[] nativeDrain(long handle);
    private static native byte[] nativeDrainStream(long handle, int maxLength);
    private static native int[] nativeState(long handle);
    private static native int[] nativeMouseState(long handle);
    private static native int[] nativeCopyRow(long handle, int externalRow);
    private static native int[] nativeCopyPalette(long handle);
    private static native boolean nativeSetPalette(long handle, int[] palette);
    private static native boolean nativeResetPalette(long handle);
    private static native boolean nativeSetColor(long handle, int slot, int argb);
    private static native boolean nativeResetColor(long handle, int slot);
    private static native boolean nativeScrollViewport(long handle, int deltaRows);
    private static native boolean nativeSetViewportRow(long handle, int row);
    private static native void nativeClearScrollCounter(long handle);
    private static native int nativeTakeEvents(long handle);
    private static native boolean nativeKeyboardSupported(long handle);
    private static native byte[] nativeEncodeKey(long handle, int key, int action, int mods,
        int consumedMods, byte[] utf8, int unshiftedCodepoint, boolean composing);
    private static native byte[] nativeEncodeMouse(long handle, int action, int button, int mods,
        int column, int row);
    private static native int nativeNotificationCount(long handle);
    private static native byte[] nativeNotification(long handle, int index, int field);
    private static native void nativeClearNotifications(long handle);
    private static native int nativeOsc99Count(long handle);
    private static native byte[] nativeOsc99Notification(long handle, int index);
    private static native void nativeClearOsc99Notifications(long handle);
    private static native boolean nativeConsumeNotificationReset(long handle);
    private static native int nativeClipboardRequestCount(long handle);
    private static native byte[] nativeClipboardRequest(long handle, int index);
    private static native int nativeClipboardRequestBel(long handle, int index);
    private static native void nativeClearClipboardRequests(long handle);
    private static native boolean nativeConsumeClipboardReset(long handle);
    private static native boolean nativeSetClipboardHost(long handle, Object host);
    private static native int nativePaste(long handle, byte[] text, int length);
    private static native int nativePasteImage(long handle, byte[] image, int length);
    private static native int[] nativeProgress(long handle);
    private static native boolean nativeRenderHeld(long handle);
    private static native int nativeMode(long handle, int mode);
    private static native boolean nativeSetColorScheme(long handle, boolean valid, boolean dark);
    private static native byte[] nativeEncodeFocus(long handle, boolean gained);
    private static native byte[] nativeEncodeColorScheme(long handle);
    private static native boolean nativeSetResizeWindowEnabled(long handle, boolean enabled);
    private static native int[] nativeTakeResizeRequest(long handle);
    private static native boolean nativeSetTerminfoName(long handle, byte[] name);
    private static native boolean nativeSetXtversion(long handle, byte[] identity);
    private static native boolean nativeSetCursorDefaults(long handle, int style, boolean blink);
    private static native int nativeSemanticPromptCount(long handle);
    private static native byte[] nativeSemanticPrompt(long handle, int index);
    private static native void nativeClearSemanticPrompts(long handle);
    private static native boolean nativeConsumeSemanticPromptReset(long handle);
    private static native long nativeProgramStatusGeneration(long handle);
    private static native byte[] nativeProgramStatusSnapshot(long handle);
    private static native void nativeDestroy(long handle);
}
