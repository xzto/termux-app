package com.termux.terminal;

/** Pure mapping between backend-neutral external cell coordinates and the visible viewport. */
final class HyperlinkHitTest {

    static final int OUT_OF_BOUNDS = -1;

    private HyperlinkHitTest() {
    }

    /**
     * Returns the zero-based row within the visible viewport for an external row,
     * or {@link #OUT_OF_BOUNDS} when the cell is outside the grid or not currently visible.
     */
    static int viewportRow(int x, int externalRow, int columns, int rows, int history, int topRow) {
        if (x < 0 || x >= columns || rows < 1 || history < 0 || topRow < -history || topRow > 0) {
            return OUT_OF_BOUNDS;
        }
        if (externalRow < -history || externalRow >= rows) return OUT_OF_BOUNDS;
        int viewportRow = externalRow - topRow;
        return viewportRow >= 0 && viewportRow < rows ? viewportRow : OUT_OF_BOUNDS;
    }
}
