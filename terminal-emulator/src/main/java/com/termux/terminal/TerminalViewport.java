package com.termux.terminal;

import android.graphics.Rect;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Backend-neutral read and view-state contract for one terminal display and its scrollback history.
 * <p>
 * Rows use the existing external coordinate range {@code -getActiveTranscriptRows() .. getRows() - 1}, where
 * rows {@code 0 .. getRows() - 1} are the visible screen and negative rows are scrollback history. All access
 * must happen on the session main thread, and returned rows are valid only until the viewport changes.
 */
public interface TerminalViewport {

    // Geometry and history

    int getColumns();

    int getRows();

    /** Number of active scrollback rows above the visible screen. */
    int getActiveTranscriptRows();

    /** Total number of accessible rows, including visible screen rows and active scrollback. */
    int getActiveRows();

    /** Row at an external row coordinate, or null if outside the accessible range. */
    @Nullable
    TerminalCellRow getRow(int externalRow);

    // Text and selection

    String getSelectedText(int selX1, int selY1, int selX2, int selY2);

    String getSelectedText(int selX1, int selY1, int selX2, int selY2, boolean joinBackLines);

    String getSelectedText(int selX1, int selY1, int selX2, int selY2, boolean joinBackLines, boolean joinFullLines);

    /** Transcript of all accessible rows without joining wrapped lines. */
    String getTranscriptTextWithoutJoinedLines();

    /** Transcript of all accessible rows with wrapped full lines joined. */
    String getTranscriptTextWithFullLinesJoined();

    /** Word at a column and external row coordinate, or an empty string if none. */
    String getWordAtLocation(int x, int y);

    /**
     * Raw OSC 8 URI at a column and external row coordinate, or null when the cell
     * has no hyperlink or is outside the visible viewport. The URI is untrusted and
     * must be validated by {@link TerminalLinkPolicy} before use.
     */
    @Nullable
    default String getHyperlinkAt(int x, int y) {
        return null;
    }

    // Presentation

    /** Live terminal color table, including OSC 4 overrides. */
    TerminalColors getColors();

    boolean isReverseVideo();

    int getCursorCol();

    int getCursorRow();

    /** Cursor style, one of the {@link TerminalEmulator} {@code TERMINAL_CURSOR_STYLE_*} constants. */
    int getCursorStyle();

    boolean shouldCursorBeVisible();

    boolean isCursorEnabled();

    // Modes

    boolean isAlternateBufferActive();

    boolean isMouseTrackingActive();

    boolean isCursorKeysApplicationMode();

    boolean isKeypadApplicationMode();

    boolean isBracketedPasteMode();

    // Pointer shape and mouse shift capture (OSC 22 / XTSHIFTESCAPE)

    int POINTER_SHAPE_DEFAULT = 0;
    int POINTER_SHAPE_CONTEXT_MENU = 1;
    int POINTER_SHAPE_HELP = 2;
    int POINTER_SHAPE_POINTER = 3;
    int POINTER_SHAPE_PROGRESS = 4;
    int POINTER_SHAPE_WAIT = 5;
    int POINTER_SHAPE_CELL = 6;
    int POINTER_SHAPE_CROSSHAIR = 7;
    int POINTER_SHAPE_TEXT = 8;
    int POINTER_SHAPE_VERTICAL_TEXT = 9;
    int POINTER_SHAPE_ALIAS = 10;
    int POINTER_SHAPE_COPY = 11;
    int POINTER_SHAPE_MOVE = 12;
    int POINTER_SHAPE_NO_DROP = 13;
    int POINTER_SHAPE_NOT_ALLOWED = 14;
    int POINTER_SHAPE_GRAB = 15;
    int POINTER_SHAPE_GRABBING = 16;
    int POINTER_SHAPE_ALL_SCROLL = 17;
    int POINTER_SHAPE_COL_RESIZE = 18;
    int POINTER_SHAPE_ROW_RESIZE = 19;
    int POINTER_SHAPE_N_RESIZE = 20;
    int POINTER_SHAPE_E_RESIZE = 21;
    int POINTER_SHAPE_S_RESIZE = 22;
    int POINTER_SHAPE_W_RESIZE = 23;
    int POINTER_SHAPE_NE_RESIZE = 24;
    int POINTER_SHAPE_NW_RESIZE = 25;
    int POINTER_SHAPE_SE_RESIZE = 26;
    int POINTER_SHAPE_SW_RESIZE = 27;
    int POINTER_SHAPE_EW_RESIZE = 28;
    int POINTER_SHAPE_NS_RESIZE = 29;
    int POINTER_SHAPE_NESW_RESIZE = 30;
    int POINTER_SHAPE_NWSE_RESIZE = 31;
    int POINTER_SHAPE_ZOOM_IN = 32;
    int POINTER_SHAPE_ZOOM_OUT = 33;

    /** Current OSC 22 pointer shape, one of the {@code POINTER_SHAPE_*} constants. */
    default int getPointerShape() {
        return POINTER_SHAPE_DEFAULT;
    }

    /**
     * Whether Shift+mouse events are captured by terminal mouse tracking, as requested
     * through XTSHIFTESCAPE. Backends without XTSHIFTESCAPE keep the existing behavior.
     */
    default boolean isMouseShiftCaptureEnabled() {
        return true;
    }

    // View and selection state

    /** Viewport scroll offset in rows: 0 is the current screen, negative values scroll into history. */
    int getTopRow();

    void setTopRow(int topRow);

    int getScrollCounter();

    void clearScrollCounter();

    boolean isAutoScrollDisabled();

    void toggleAutoScrollDisabled();

    void setCursorBlinkingEnabled(boolean cursorBlinkingEnabled);

    void setCursorBlinkState(boolean cursorBlinkState);

    // Interaction

    /**
     * Send a mouse event. The button is one of the {@link TerminalEmulator} {@code MOUSE_*}
     * left/middle/right, motion or wheel constants; column and row are one-based terminal
     * coordinates. Backends may ignore motion modes they do not implement.
     */
    void sendMouseEvent(int button, int column, int row, boolean pressed);

    /**
     * Send a mouse event with modifiers in the {@link TerminalKeyEvent} {@code MOD_*} layout.
     * Backends without modifier reporting ignore them.
     */
    default void sendMouseEvent(int button, int column, int row, boolean pressed, int modifiers) {
        sendMouseEvent(button, column, row, pressed);
    }

    // Optional Java image hooks

    /** Bitmap for a cell style containing a {@link TextStyle#TERMINAL_BITMAP} slice, or null if absent. */
    @Nullable
    TerminalBitmap getTerminalBitmap(long style);

    /** Source rect of the bitmap slice encoded in a style, or null if absent. */
    @Nullable
    Rect getSixelRect(long style);

    /** Writes the source rect of the bitmap slice encoded in a style into a new rect. */
    @NonNull
    Rect getSixelRect(long style, @NonNull TerminalBitmap terminalBitmap);

    /** Sets the source rect of the bitmap slice encoded in a style on a reusable rect. */
    void setSixelRect(long style, @NonNull TerminalBitmap terminalBitmap, @NonNull Rect rect);

}
