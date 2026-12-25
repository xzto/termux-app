package com.termux.terminal;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class GhosttyCellRowTest {

    private static int[] frame(int externalRow, int columns, String[] cellTexts, int[] widths) {
        int base = GhosttyVt.ROW_HEADER + columns * GhosttyVt.ROW_CELL;
        StringBuilder payload = new StringBuilder();
        int[] offsets = new int[columns];
        int[] lengths = new int[columns];
        for (int column = 0; column < columns; column++) {
            offsets[column] = payload.length();
            if (widths[column] != 0) payload.append(cellTexts[column]);
            lengths[column] = payload.length() - offsets[column];
        }
        int[] words = new int[base + payload.length()];
        words[0] = externalRow;
        words[1] = columns;
        words[2] = 0;
        words[3] = payload.length();
        words[4] = words.length;
        for (int column = 0; column < columns; column++) {
            int cell = GhosttyVt.ROW_HEADER + column * GhosttyVt.ROW_CELL;
            words[cell] = offsets[column];
            words[cell + 1] = lengths[column];
            words[cell + 2] = widths[column];
        }
        for (int i = 0; i < payload.length(); i++) {
            words[base + i] = payload.charAt(i);
        }
        return words;
    }

    @Test
    public void mapsCompactCellsAndSpacerTails() {
        String flag = "\uD83C\uDDFA\uD83C\uDDF8";
        int[] words = frame(0, 3, new String[]{flag, "", "A"}, new int[]{2, 0, 1});
        GhosttyViewport.GhosttyCellRow row = GhosttyViewport.GhosttyCellRow.fromPacked(words, 0, 3);
        assertEquals(5, row.getSpaceUsed());
        assertEquals(2, row.getColumnWidth(0));
        assertEquals(0, row.getColumnWidth(1));
        assertEquals(1, row.getColumnWidth(2));
        assertEquals(0, row.findStartOfColumn(0));
        assertEquals(0, row.findStartOfColumn(1));
        assertEquals(4, row.findStartOfColumn(2));
        assertEquals(5, row.findStartOfColumn(3));
        assertEquals(flag, new String(row.getText(), 0, 4));
        assertEquals('A', row.getText()[4]);
    }

    @Test
    public void clampsWideCellAtLastColumn() {
        int[] words = frame(0, 2, new String[]{"a", "\u4e2d"}, new int[]{1, 2});
        GhosttyViewport.GhosttyCellRow row = GhosttyViewport.GhosttyCellRow.fromPacked(words, 0, 2);
        assertEquals(1, row.getColumnWidth(0));
        assertEquals(1, row.getColumnWidth(1));
        assertEquals(1, row.findStartOfColumn(1));
        assertEquals(2, row.findStartOfColumn(2));
    }

    @Test
    public void rejectsUnreferencedTrailingPayload() {
        int[] words = frame(0, 2, new String[]{"a", "b"}, new int[]{1, 1});
        int[] withTrailing = Arrays.copyOf(words, words.length + 1);
        withTrailing[3] = 3;
        withTrailing[4] = withTrailing.length;
        withTrailing[words.length] = 'c';
        assertThrows(IllegalArgumentException.class,
            () -> GhosttyViewport.GhosttyCellRow.fromPacked(withTrailing, 0, 2));
    }

    @Test
    public void rejectsInvalidCellBounds() {
        int[] missingSpacer = frame(0, 3, new String[]{"a", "b", "c"}, new int[]{2, 1, 1});
        assertThrows(IllegalArgumentException.class,
            () -> GhosttyViewport.GhosttyCellRow.fromPacked(missingSpacer, 0, 3));

        int[] invalidSpacer = frame(0, 2, new String[]{"a", ""}, new int[]{1, 0});
        assertThrows(IllegalArgumentException.class,
            () -> GhosttyViewport.GhosttyCellRow.fromPacked(invalidSpacer, 0, 2));

        int[] badOffset = frame(0, 2, new String[]{"a", "b"}, new int[]{1, 1});
        badOffset[GhosttyVt.ROW_HEADER] = 1;
        assertThrows(IllegalArgumentException.class,
            () -> GhosttyViewport.GhosttyCellRow.fromPacked(badOffset, 0, 2));

        int[] badLength = frame(0, 2, new String[]{"a", "b"}, new int[]{1, 1});
        badLength[GhosttyVt.ROW_HEADER + GhosttyVt.ROW_CELL + 1] = 2;
        assertThrows(IllegalArgumentException.class,
            () -> GhosttyViewport.GhosttyCellRow.fromPacked(badLength, 0, 2));

        int[] badWidth = frame(0, 2, new String[]{"a", "b"}, new int[]{1, 1});
        badWidth[GhosttyVt.ROW_HEADER + GhosttyVt.ROW_CELL + 2] = 3;
        assertThrows(IllegalArgumentException.class,
            () -> GhosttyViewport.GhosttyCellRow.fromPacked(badWidth, 0, 2));

        int[] badHeader = frame(0, 2, new String[]{"a", "b"}, new int[]{1, 1});
        badHeader[0] = 1;
        assertThrows(IllegalArgumentException.class,
            () -> GhosttyViewport.GhosttyCellRow.fromPacked(badHeader, 0, 2));
    }
}
