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
