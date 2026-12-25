package com.termux.terminal;

import android.graphics.Rect;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Viewport backed by the Ghostty native terminal. Native rows are copied on demand and the
 * display is frozen into ordinary Java rows before the native handle is released on close.
 */
final class GhosttyViewport implements TerminalViewport {

    interface MouseOutput {
        void write(byte[] data, int offset, int count);
    }

    private static final int STATE_COLUMNS = GhosttyVt.STATE_COLUMNS;
    private static final int STATE_ROWS = GhosttyVt.STATE_ROWS;
    private static final int STATE_HISTORY_ROWS = GhosttyVt.STATE_HISTORY_ROWS;
    private static final int STATE_VIEWPORT_TOP_ROW = GhosttyVt.STATE_VIEWPORT_TOP_ROW;
    private static final int STATE_CURSOR_COL = GhosttyVt.STATE_CURSOR_COL;
    private static final int STATE_CURSOR_ROW = GhosttyVt.STATE_CURSOR_ROW;
    private static final int STATE_CURSOR_STYLE = GhosttyVt.STATE_CURSOR_STYLE;
    private static final int STATE_SCROLL_COUNTER = GhosttyVt.STATE_SCROLL_COUNTER;
    private static final int STATE_FOREGROUND = GhosttyVt.STATE_FOREGROUND;
    private static final int STATE_BACKGROUND = GhosttyVt.STATE_BACKGROUND;
    private static final int STATE_CURSOR_COLOR = GhosttyVt.STATE_CURSOR_COLOR;
    private static final int STATE_FLAGS = GhosttyVt.STATE_FLAGS;

    private final GhosttyViewportSource vt;
    private final MouseOutput mouseOutput;
    private final TerminalColors colors = new TerminalColors();
    private int[] state;
    private boolean stateValid;
    private boolean colorsValid;

    private boolean frozen;
    private int[] frozenState;
    private int[] frozenColors;
    private GhosttyCellRow[] frozenRows;

    private boolean mouseStateValid;
    private int pointerShape = TerminalViewport.POINTER_SHAPE_DEFAULT;
    private int mouseShiftCapture = GhosttyVt.MOUSE_SHIFT_CAPTURE_UNSET;

    private boolean cursorBlinkingEnabled;
    private boolean cursorBlinkState = true;
    private boolean autoScrollDisabled;

    GhosttyViewport(GhosttyVt vt) {
        this((GhosttyViewportSource) vt, null);
    }

    GhosttyViewport(GhosttyViewportSource vt, MouseOutput mouseOutput) {
        if (vt == null) throw new IllegalArgumentException("vt == null");
        this.vt = vt;
        this.mouseOutput = mouseOutput;
    }

    /** Drop cached native state after the owning backend mutates the terminal. */
    synchronized void invalidate() {
        if (frozen) return;
        stateValid = false;
        colorsValid = false;
        mouseStateValid = false;
    }

    /**
     * Freeze the current display before the native handle is destroyed. Best effort: a failed
     * copy leaves the affected row null rather than preventing resource cleanup.
     */
    synchronized void freeze() {
        if (frozen) return;
        // Best effort: frozen getters keep the last shape/shift state without native calls.
        ensureMouseState();
        int[] snapshot;
        int[] palette;
        try {
            snapshot = vt.state();
            palette = vt.colors();
        } catch (RuntimeException | Error failure) {
            return;
        }
        int[] retainedState = snapshot.clone();
        int[] retainedColors = new int[TextStyle.NUM_INDEXED_COLORS];
        fillColors(colors.mCurrentColors, retainedColors, retainedState, palette);

        int history = retainedState[STATE_HISTORY_ROWS];
        int rows = retainedState[STATE_ROWS];
        int columns = retainedState[STATE_COLUMNS];
        GhosttyCellRow[] retainedRows = new GhosttyCellRow[history + rows];
        for (int i = 0; i < retainedRows.length; i++) {
            int externalRow = i - history;
            try {
                retainedRows[i] = GhosttyCellRow.fromPacked(vt.copyRow(externalRow), externalRow, columns);
            } catch (RuntimeException | Error ignored) {
                retainedRows[i] = null;
            }
        }
        frozenState = retainedState;
        frozenColors = retainedColors;
        frozenRows = retainedRows;
        frozen = true;
        state = retainedState;
        stateValid = true;
        colorsValid = false;
    }

    private int[] state() {
        if (state == null || !stateValid) {
            state = vt.state();
            stateValid = true;
        }
        return state;
    }

    private boolean ensureMouseState() {
        if (frozen || mouseStateValid) return true;
        try {
            int[] value = vt.mouseState();
            if (value == null || value.length != GhosttyVt.MOUSE_STATE_WORD_COUNT) return false;
            pointerShape = value[0] >= TerminalViewport.POINTER_SHAPE_DEFAULT
                && value[0] <= TerminalViewport.POINTER_SHAPE_ZOOM_OUT
                ? value[0] : TerminalViewport.POINTER_SHAPE_DEFAULT;
            mouseShiftCapture = value[1] == GhosttyVt.MOUSE_SHIFT_CAPTURE_FALSE
                || value[1] == GhosttyVt.MOUSE_SHIFT_CAPTURE_TRUE
                ? value[1] : GhosttyVt.MOUSE_SHIFT_CAPTURE_UNSET;
            mouseStateValid = true;
            return true;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    @Override
    public synchronized TerminalCellRow getRow(int externalRow) {
        int[] current = state();
        int history = current[STATE_HISTORY_ROWS];
        if (externalRow < -history || externalRow >= current[STATE_ROWS]) return null;
        if (frozen) return frozenRows[externalRow + history];
        try {
            return GhosttyCellRow.fromPacked(vt.copyRow(externalRow), externalRow, current[STATE_COLUMNS]);
        } catch (RuntimeException failure) {
            return null;
        }
    }

    @Override public synchronized int getColumns() { return state()[STATE_COLUMNS]; }
    @Override public synchronized int getRows() { return state()[STATE_ROWS]; }
    @Override public synchronized int getActiveTranscriptRows() { return state()[STATE_HISTORY_ROWS]; }
    @Override public synchronized int getActiveRows() { return state()[STATE_HISTORY_ROWS] + state()[STATE_ROWS]; }

    @Override
    public synchronized String getSelectedText(int selX1, int selY1, int selX2, int selY2) {
        return getSelectedText(selX1, selY1, selX2, selY2, true);
    }

    @Override
    public synchronized String getSelectedText(int selX1, int selY1, int selX2, int selY2, boolean joinBackLines) {
        return getSelectedText(selX1, selY1, selX2, selY2, joinBackLines, false);
    }

    @Override
    public synchronized String getSelectedText(int selX1, int selY1, int selX2, int selY2,
                                               boolean joinBackLines, boolean joinFullLines) {
        final int columns = getColumns();
        final int screenRows = getRows();
        final int history = getActiveTranscriptRows();
        final StringBuilder builder = new StringBuilder();
        if (selY1 < -history) selY1 = -history;
        if (selY2 >= screenRows) selY2 = screenRows - 1;
        if (selX1 < 0) selX1 = 0;
        if (selX1 > columns) selX1 = columns;
        if (selX2 < -1) selX2 = -1;
        if (selX2 >= columns) selX2 = columns - 1;

        for (int row = selY1; row <= selY2; row++) {
            int x1 = (row == selY1) ? selX1 : 0;
            int x2;
            if (row == selY2) {
                x2 = selX2 + 1;
                if (x2 > columns) x2 = columns;
            } else {
                x2 = columns;
            }
            GhosttyCellRow lineObject = (GhosttyCellRow) getRow(row);
            if (lineObject == null) continue;
            int x1Index = lineObject.findStartOfColumn(x1);
            int x2Index = (x2 < columns) ? lineObject.findStartOfColumn(x2) : lineObject.getSpaceUsed();
            if (x2Index == x1Index) {
                // Selected the start of a wide character.
                x2Index = lineObject.findStartOfColumn(Math.min(x2 + 1, columns));
            }
            char[] line = lineObject.getText();
            int end = Math.min(x2Index, lineObject.getSpaceUsed());
            if (x1Index > end) x1Index = end;
            int lastPrintingCharIndex = -1;
            boolean rowLineWrap = lineObject.isLineWrapped();
            if (rowLineWrap && x2 == columns) {
                // If the line was wrapped, we should not lose trailing space.
                lastPrintingCharIndex = end - 1;
            } else {
                for (int i = x1Index; i < end; ++i) {
                    if (line[i] != ' ') lastPrintingCharIndex = i;
                }
            }
            int len = lastPrintingCharIndex - x1Index + 1;
            if (lastPrintingCharIndex != -1 && len > 0) builder.append(line, x1Index, len);

            boolean lineFillsWidth = lastPrintingCharIndex == end - 1;
            if ((!joinBackLines || !rowLineWrap) && (!joinFullLines || !lineFillsWidth)
                && row < selY2 && row < screenRows - 1) builder.append('\n');
        }
        return builder.toString();
    }

    @Override
    public synchronized String getTranscriptTextWithoutJoinedLines() {
        return getSelectedText(0, -getActiveTranscriptRows(), getColumns(), getRows(), false).trim();
    }

    @Override
    public synchronized String getTranscriptTextWithFullLinesJoined() {
        return getSelectedText(0, -getActiveTranscriptRows(), getColumns(), getRows(), true, true).trim();
    }

    @Override
    public synchronized String getWordAtLocation(int x, int y) {
        int columns = getColumns();
        int rows = getRows();
        int history = getActiveTranscriptRows();
        if (x < 0 || x >= columns || y < -history || y >= rows) return "";
        int y1 = y;
        int y2 = y;
        while (y1 > -history && !getSelectedText(0, y1 - 1, columns, y, true, true).contains("\n")) {
            y1--;
        }
        while (y2 < rows && !getSelectedText(0, y, columns, y2 + 1, true, true).contains("\n")) {
            y2++;
        }
        String text = getSelectedText(0, y1, columns, y2, true, true);
        int textOffset = (y - y1) * columns + x;
        if (textOffset >= text.length()) return "";
        int x1 = text.lastIndexOf(' ', textOffset);
        int x2 = text.indexOf(' ', textOffset);
        if (x2 == -1) x2 = text.length();
        if (x1 == x2) return "";
        return text.substring(x1 + 1, x2);
    }

    @Override
    public synchronized String getHyperlinkAt(int x, int y) {
        if (frozen) return null;
        int[] current = state();
        int row = HyperlinkHitTest.viewportRow(x, y, current[STATE_COLUMNS], current[STATE_ROWS],
            current[STATE_HISTORY_ROWS], current[STATE_VIEWPORT_TOP_ROW]);
        if (row == HyperlinkHitTest.OUT_OF_BOUNDS) return null;
        try {
            return vt.hyperlink(x, row);
        } catch (RuntimeException failure) {
            return null;
        }
    }

    @Override
    public synchronized TerminalColors getColors() {
        if (!colorsValid) {
            int[] palette;
            if (frozen) {
                palette = null;
            } else {
                try {
                    palette = vt.colors();
                } catch (RuntimeException failure) {
                    palette = null;
                }
            }
            if (frozen) {
                System.arraycopy(frozenColors, 0, colors.mCurrentColors, 0, TextStyle.NUM_INDEXED_COLORS);
            } else if (palette != null) {
                fillColors(colors.mCurrentColors, colors.mCurrentColors, state(), palette);
            }
            colorsValid = true;
        }
        return colors;
    }

    private static void fillColors(int[] base, int[] out, int[] state, int[] palette) {
        System.arraycopy(base, 0, out, 0, TextStyle.NUM_INDEXED_COLORS);
        if (palette != null) {
            for (int i = 0; i < 256; i++) {
                int value = palette[3 + i];
                if (value != -1) out[i] = 0xff000000 | value;
            }
            int fg = state[STATE_FOREGROUND];
            if (fg == -1) fg = palette[0];
            if (fg != -1) out[TextStyle.COLOR_INDEX_FOREGROUND] = 0xff000000 | fg;
            int bg = state[STATE_BACKGROUND];
            if (bg == -1) bg = palette[1];
            if (bg != -1) out[TextStyle.COLOR_INDEX_BACKGROUND] = 0xff000000 | bg;
            int cursor = state[STATE_CURSOR_COLOR];
            if (cursor == -1) cursor = palette[2];
            if (cursor != -1) out[TextStyle.COLOR_INDEX_CURSOR] = 0xff000000 | cursor;
        }
    }

    @Override public synchronized boolean isReverseVideo() {
        return (state()[STATE_FLAGS] & GhosttyVt.STATE_REVERSE_VIDEO) != 0;
    }

    @Override public synchronized int getCursorCol() { return state()[STATE_CURSOR_COL]; }
    @Override public synchronized int getCursorRow() { return state()[STATE_CURSOR_ROW]; }

    @Override public synchronized int getCursorStyle() {
        int style = state()[STATE_CURSOR_STYLE];
        if (style == TerminalEmulator.TERMINAL_CURSOR_STYLE_UNDERLINE
            || style == TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR) return style;
        return TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK;
    }

    @Override public synchronized boolean isCursorEnabled() {
        return (state()[STATE_FLAGS] & GhosttyVt.STATE_CURSOR_VISIBLE) != 0;
    }

    @Override public synchronized boolean shouldCursorBeVisible() {
        return isCursorEnabled() && (cursorBlinkingEnabled ? cursorBlinkState : true);
    }

    @Override public synchronized boolean isAlternateBufferActive() {
        return (state()[STATE_FLAGS] & GhosttyVt.STATE_ALTERNATE_SCREEN) != 0;
    }

    @Override public synchronized boolean isMouseTrackingActive() {
        // Ghostty exposes the raw OR of DECSET 9/1000/1002/1003 here, while the
        // encoder follows the effective last-set mode. A stale mode left enabled
        // after clearing the last-set mode can therefore keep routing active
        // until every tracking mode is cleared.
        return (state()[STATE_FLAGS] & GhosttyVt.STATE_MOUSE_TRACKING) != 0;
    }

    @Override public synchronized boolean isCursorKeysApplicationMode() {
        return (state()[STATE_FLAGS] & GhosttyVt.STATE_CURSOR_KEYS_APP) != 0;
    }

    @Override public synchronized boolean isKeypadApplicationMode() {
        return (state()[STATE_FLAGS] & GhosttyVt.STATE_KEYPAD_APP) != 0;
    }

    @Override public synchronized boolean isBracketedPasteMode() {
        return (state()[STATE_FLAGS] & GhosttyVt.STATE_BRACKETED_PASTE) != 0;
    }

    @Override public synchronized int getPointerShape() {
        return ensureMouseState() ? pointerShape : TerminalViewport.POINTER_SHAPE_DEFAULT;
    }

    @Override public synchronized boolean isMouseShiftCaptureEnabled() {
        return ensureMouseState() && mouseShiftCapture == GhosttyVt.MOUSE_SHIFT_CAPTURE_TRUE;
    }

    @Override public synchronized int getTopRow() {
        return state()[STATE_VIEWPORT_TOP_ROW];
    }

    @Override
    public synchronized void setTopRow(int topRow) {
        int history = state()[STATE_HISTORY_ROWS];
        int clamped = Math.max(-history, Math.min(0, topRow));
        if (frozen) {
            frozenState[STATE_VIEWPORT_TOP_ROW] = clamped;
            return;
        }
        if (state()[STATE_VIEWPORT_TOP_ROW] == clamped) return;
        vt.setViewportRow(clamped + history);
        state()[STATE_VIEWPORT_TOP_ROW] = clamped;
    }

    @Override public synchronized int getScrollCounter() { return state()[STATE_SCROLL_COUNTER]; }

    @Override
    public synchronized void clearScrollCounter() {
        if (frozen) {
            frozenState[STATE_SCROLL_COUNTER] = 0;
            return;
        }
        vt.clearScrollCounter();
        state()[STATE_SCROLL_COUNTER] = 0;
    }

    @Override public synchronized boolean isAutoScrollDisabled() { return autoScrollDisabled; }

    @Override public synchronized void toggleAutoScrollDisabled() { autoScrollDisabled = !autoScrollDisabled; }

    @Override public synchronized void setCursorBlinkingEnabled(boolean cursorBlinkingEnabled) {
        this.cursorBlinkingEnabled = cursorBlinkingEnabled;
    }

    @Override public synchronized void setCursorBlinkState(boolean cursorBlinkState) {
        this.cursorBlinkState = cursorBlinkState;
    }

    @Override
    public void sendMouseEvent(int button, int column, int row, boolean pressed) {
        sendMouseEvent(button, column, row, pressed, 0);
    }

    @Override
    public void sendMouseEvent(int button, int column, int row, boolean pressed, int modifiers) {
        MouseOutput output = mouseOutput;
        if (output == null) return;
        byte[] encoded;
        synchronized (this) {
            if (frozen) return;
            int action;
            int mouseButton;
            switch (button) {
                case TerminalEmulator.MOUSE_LEFT_BUTTON:
                    action = pressed ? GhosttyVt.MOUSE_ACTION_PRESS : GhosttyVt.MOUSE_ACTION_RELEASE;
                    mouseButton = GhosttyVt.MOUSE_BUTTON_LEFT;
                    break;
                case TerminalEmulator.MOUSE_MIDDLE_BUTTON:
                    action = pressed ? GhosttyVt.MOUSE_ACTION_PRESS : GhosttyVt.MOUSE_ACTION_RELEASE;
                    mouseButton = GhosttyVt.MOUSE_BUTTON_MIDDLE;
                    break;
                case TerminalEmulator.MOUSE_RIGHT_BUTTON:
                    action = pressed ? GhosttyVt.MOUSE_ACTION_PRESS : GhosttyVt.MOUSE_ACTION_RELEASE;
                    mouseButton = GhosttyVt.MOUSE_BUTTON_RIGHT;
                    break;
                case TerminalEmulator.MOUSE_LEFT_BUTTON_MOVED:
                    action = GhosttyVt.MOUSE_ACTION_MOTION;
                    mouseButton = GhosttyVt.MOUSE_BUTTON_LEFT;
                    break;
                case TerminalEmulator.MOUSE_MIDDLE_BUTTON_MOVED:
                    action = GhosttyVt.MOUSE_ACTION_MOTION;
                    mouseButton = GhosttyVt.MOUSE_BUTTON_MIDDLE;
                    break;
                case TerminalEmulator.MOUSE_RIGHT_BUTTON_MOVED:
                    action = GhosttyVt.MOUSE_ACTION_MOTION;
                    mouseButton = GhosttyVt.MOUSE_BUTTON_RIGHT;
                    break;
                case TerminalEmulator.MOUSE_NO_BUTTON_MOVED:
                    action = GhosttyVt.MOUSE_ACTION_MOTION;
                    mouseButton = GhosttyVt.MOUSE_BUTTON_UNKNOWN;
                    break;
                case TerminalEmulator.MOUSE_WHEELUP_BUTTON:
                    action = pressed ? GhosttyVt.MOUSE_ACTION_PRESS : GhosttyVt.MOUSE_ACTION_RELEASE;
                    mouseButton = GhosttyVt.MOUSE_BUTTON_FOUR;
                    break;
                case TerminalEmulator.MOUSE_WHEELDOWN_BUTTON:
                    action = pressed ? GhosttyVt.MOUSE_ACTION_PRESS : GhosttyVt.MOUSE_ACTION_RELEASE;
                    mouseButton = GhosttyVt.MOUSE_BUTTON_FIVE;
                    break;
                default:
                    return;
            }
            try {
                encoded = vt.encodeMouse(action, mouseButton,
                    modifiers & TerminalKeyEvent.MOD_MASK, column, row);
            } catch (RuntimeException closed) {
                return;
            }
        }
        if (encoded != null && encoded.length > 0)
            output.write(encoded, 0, encoded.length);
    }

    @Override public synchronized TerminalBitmap getTerminalBitmap(long style) { return null; }
    @Override public synchronized Rect getSixelRect(long style) { return null; }

    @Override
    public synchronized Rect getSixelRect(long style, @NonNull TerminalBitmap terminalBitmap) {
        return new Rect();
    }

    @Override
    public synchronized void setSixelRect(long style, @NonNull TerminalBitmap terminalBitmap, @NonNull Rect rect) { }

    /** Packed row decoded into the same text/style shape the renderer expects from TerminalRow. */
    static final class GhosttyCellRow implements TerminalCellRow {
        private final char[] text;
        private final long[] styles;
        private final int[] columnStarts;
        private final int[] columnWidths;
        private final int columns;
        private final boolean wrapped;

        private GhosttyCellRow(char[] text, long[] styles, int[] columnStarts, int[] columnWidths,
                               int columns, boolean wrapped) {
            this.text = text;
            this.styles = styles;
            this.columnStarts = columnStarts;
            this.columnWidths = columnWidths;
            this.columns = columns;
            this.wrapped = wrapped;
        }

        static GhosttyCellRow fromPacked(int[] words, int externalRow, int columns) {
            if (words == null || columns < 1 || columns > 512)
                throw new IllegalArgumentException("Invalid row frame");
            int base = GhosttyVt.ROW_HEADER + columns * GhosttyVt.ROW_CELL;
            if (words.length < base || words.length > base + columns * 64)
                throw new IllegalArgumentException("Invalid row size");
            if (words[0] != externalRow || words[1] != columns)
                throw new IllegalArgumentException("Invalid row header");
            int wrappedFlag = words[2];
            if (wrappedFlag != 0 && wrappedFlag != 1) throw new IllegalArgumentException("Invalid wrap flag");
            int textLength = words[3];
            int total = words[4];
            if (textLength < 0 || total != words.length || total != base + textLength)
                throw new IllegalArgumentException("Invalid row payload");
            char[] text = new char[textLength];
            long[] styles = new long[columns];
            int[] columnStarts = new int[columns];
            int[] columnWidths = new int[columns];
            int expectedOffset = 0;
            for (int column = 0; column < columns; column++) {
                int cell = GhosttyVt.ROW_HEADER + column * GhosttyVt.ROW_CELL;
                int offset = words[cell];
                int length = words[cell + 1];
                int width = words[cell + 2];
                if (width < 0 || width > 2 || offset != expectedOffset || length < 0
                    || offset > textLength - length)
                    throw new IllegalArgumentException("Invalid row cell");
                styles[column] = ((long) words[cell + 4] << 32) | (words[cell + 3] & 0xffffffffL);
                if (width == 0) {
                    if (length != 0 || column == 0 || columnWidths[column - 1] != 2)
                        throw new IllegalArgumentException("Invalid spacer cell");
                    columnStarts[column] = columnStarts[column - 1];
                } else {
                    if (column > 0 && columnWidths[column - 1] == 2)
                        throw new IllegalArgumentException("Missing spacer cell");
                    columnStarts[column] = offset;
                    width = Math.min(width, columns - column);
                }
                columnWidths[column] = width;
                for (int i = 0; i < length; i++) {
                    int unit = words[base + offset + i];
                    if ((unit & ~0xffff) != 0) throw new IllegalArgumentException("Invalid UTF-16 unit");
                    text[offset + i] = (char) unit;
                }
                expectedOffset += length;
            }
            if (expectedOffset != textLength)
                throw new IllegalArgumentException("Invalid row payload");
            return new GhosttyCellRow(text, styles, columnStarts, columnWidths, columns, wrappedFlag == 1);
        }

        @Override
        public int getColumnWidth(int column) {
            if (column < 0 || column >= columns) return 0;
            return columnWidths[column];
        }

        @Override
        public int findStartOfColumn(int column) {
            if (column >= columns) return text.length;
            if (column < 0) return 0;
            return columnStarts[column];
        }

        @Override public char[] getText() { return text; }
        @Override public int getSpaceUsed() { return text.length; }
        @Override public long getStyle(int column) { return styles[column]; }
        @Override public boolean isLineWrapped() { return wrapped; }
    }
}
