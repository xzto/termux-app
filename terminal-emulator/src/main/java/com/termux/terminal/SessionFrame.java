package com.termux.terminal;

/** Immutable copy of the bridge's active-grid snapshot, not a scrollback or renderer API. */
final class SessionFrame {
    private static final int HEADER = 5;
    private static final int CELL = 6;
    private static final int MAX_DIMENSION = 512;
    private final int[] words;
    private final int columns;
    private final int rows;

    SessionFrame(int[] snapshot) {
        if (snapshot == null || snapshot.length < HEADER || snapshot.length > capacity(MAX_DIMENSION * MAX_DIMENSION))
            throw new IllegalArgumentException("Invalid frame size");
        // Bound the allocation first, then validate only the private copy.
        words = snapshot.clone();
        columns = words[0];
        rows = words[1];
        if (columns < 1 || columns > MAX_DIMENSION || rows < 1 || rows > MAX_DIMENSION)
            throw new IllegalArgumentException("Invalid frame dimensions");
        int cells = columns * rows;
        int payload = HEADER + cells * CELL;
        if (words.length < payload || words.length > capacity(cells) ||
            words[2] < 0 || words[2] >= columns ||
            words[3] < 0 || words[3] >= rows || (words[4] != 0 && words[4] != 1))
            throw new IllegalArgumentException("Invalid frame header");
        // copy_cell packs clusters consecutively, including zero-length cells at the current offset.
        int next = payload;
        for (int i = HEADER; i < payload; i += CELL) {
            int length = words[i + 1], width = words[i + 2];
            if (words[i] != next || length < 0 || length > words.length - next || width < 0 || width > 2 ||
                !validColor(words[i + 4]) || !validColor(words[i + 5]))
                throw new IllegalArgumentException("Invalid frame cell");
            next += length;
        }
        if (next != words.length) throw new IllegalArgumentException("Unexpected trailing frame data");
        for (int i = payload; i < next; i++) {
            int cp = words[i];
            if (!Character.isValidCodePoint(cp) || (cp >= 0xd800 && cp <= 0xdfff))
                throw new IllegalArgumentException("Invalid frame text");
        }
    }

    // vt_snapshot bounds the aggregate UTF-32 payload, not individual clusters.
    private static int capacity(int cells) {
        return HEADER + cells * CELL + cells * 4 + 256;
    }

    private static boolean validColor(int color) {
        return color == -1 || (color >= 0 && color <= 0xffffff) ||
            (color >= 0x01000000 && color <= 0x010000ff);
    }

    int getColumns() { return columns; }
    int getRows() { return rows; }
    int getCursorColumn() { return words[2]; }
    int getCursorRow() { return words[3]; }
    boolean isCursorVisible() { return words[4] != 0; }

    private int cell(int column, int row) {
        if (column < 0 || column >= columns || row < 0 || row >= rows)
            throw new IndexOutOfBoundsException("Cell outside frame");
        return HEADER + (row * columns + column) * CELL;
    }

    String getText(int column, int row) {
        int cell = cell(column, row);
        StringBuilder text = new StringBuilder();
        for (int i = words[cell], end = i + words[cell + 1]; i < end; i++) text.appendCodePoint(words[i]);
        return text.toString();
    }

    int getWidth(int column, int row) { return words[cell(column, row) + 2]; }
    int getFlags(int column, int row) { return words[cell(column, row) + 3]; }
    int getForeground(int column, int row) { return words[cell(column, row) + 4]; }
    int getBackground(int column, int row) { return words[cell(column, row) + 5]; }
}
