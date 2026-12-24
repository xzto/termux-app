package com.termux.terminal;

import junit.framework.TestCase;

public class HyperlinkHitTestTest extends TestCase {

    public void testBoundsRejectOutOfGridCells() {
        assertEquals(HyperlinkHitTest.OUT_OF_BOUNDS,
            HyperlinkHitTest.viewportRow(-1, 0, 10, 4, 5, 0));
        assertEquals(HyperlinkHitTest.OUT_OF_BOUNDS,
            HyperlinkHitTest.viewportRow(10, 0, 10, 4, 5, 0));
        assertEquals(HyperlinkHitTest.OUT_OF_BOUNDS,
            HyperlinkHitTest.viewportRow(0, 4, 10, 4, 5, 0));
        assertEquals(HyperlinkHitTest.OUT_OF_BOUNDS,
            HyperlinkHitTest.viewportRow(0, -6, 10, 4, 5, 0));
        assertEquals(HyperlinkHitTest.OUT_OF_BOUNDS,
            HyperlinkHitTest.viewportRow(0, 0, 10, 4, 5, -6));
        assertEquals(HyperlinkHitTest.OUT_OF_BOUNDS,
            HyperlinkHitTest.viewportRow(0, 0, 10, 4, 5, 1));
        assertEquals(0, HyperlinkHitTest.viewportRow(0, 0, 10, 4, 5, 0));
        assertEquals(3, HyperlinkHitTest.viewportRow(9, 3, 10, 4, 5, 0));
    }

    public void testScrollMapsVisibleHistoryAndActiveRows() {
        int columns = 10;
        int rows = 4;
        int history = 20;

        // Unscrolled: only active rows 0..rows-1 are visible.
        assertEquals(0, HyperlinkHitTest.viewportRow(0, 0, columns, rows, history, 0));
        assertEquals(3, HyperlinkHitTest.viewportRow(0, 3, columns, rows, history, 0));
        assertEquals(HyperlinkHitTest.OUT_OF_BOUNDS,
            HyperlinkHitTest.viewportRow(0, -1, columns, rows, history, 0));

        // Scrolled two rows into history: top row is -2, visible rows end at +1.
        int top = -2;
        assertEquals(0, HyperlinkHitTest.viewportRow(0, -2, columns, rows, history, top));
        assertEquals(1, HyperlinkHitTest.viewportRow(0, -1, columns, rows, history, top));
        assertEquals(2, HyperlinkHitTest.viewportRow(0, 0, columns, rows, history, top));
        assertEquals(3, HyperlinkHitTest.viewportRow(0, 1, columns, rows, history, top));
        assertEquals(HyperlinkHitTest.OUT_OF_BOUNDS,
            HyperlinkHitTest.viewportRow(0, 2, columns, rows, history, top));
        assertEquals(HyperlinkHitTest.OUT_OF_BOUNDS,
            HyperlinkHitTest.viewportRow(0, -3, columns, rows, history, top));

        // Scrolled to the oldest history row.
        int oldest = -history;
        assertEquals(0, HyperlinkHitTest.viewportRow(0, oldest, columns, rows, history, oldest));
        assertEquals(rows - 1,
            HyperlinkHitTest.viewportRow(0, oldest + rows - 1, columns, rows, history, oldest));
        assertEquals(HyperlinkHitTest.OUT_OF_BOUNDS,
            HyperlinkHitTest.viewportRow(0, oldest + rows, columns, rows, history, oldest));
        assertEquals(HyperlinkHitTest.OUT_OF_BOUNDS,
            HyperlinkHitTest.viewportRow(0, oldest - 1, columns, rows, history, oldest));
    }

}
