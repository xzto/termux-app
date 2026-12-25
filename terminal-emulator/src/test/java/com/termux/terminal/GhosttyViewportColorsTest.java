package com.termux.terminal;

import org.junit.Assert;
import org.junit.Test;

import java.util.Arrays;

public class GhosttyViewportColorsTest {

    private static final class FakeSource extends GhosttyViewportSource {
        final int[] state = new int[GhosttyVt.STATE_WORD_COUNT];
        int[] palette = new int[259];
        int selectionColor;

        FakeSource() {
            state[GhosttyVt.STATE_COLUMNS] = 10;
            state[GhosttyVt.STATE_ROWS] = 4;
            state[GhosttyVt.STATE_FOREGROUND] = 0xff112233;
            state[GhosttyVt.STATE_BACKGROUND] = 0xff445566;
            state[GhosttyVt.STATE_CURSOR_COLOR] = 0xff778899;
            Arrays.fill(palette, -1);
        }

        @Override public int[] state() { return state; }
        @Override public int[] colors() { return palette; }
        @Override public int selectionColor() { return selectionColor; }
        @Override public int[] copyRow(int externalRow) { return null; }
        @Override public String hyperlink(int x, int y) { return null; }
        @Override public void setViewportRow(int row) { }
        @Override public void clearScrollCounter() { }
        @Override public byte[] encodeMouse(int action, int button, int mods, int column, int row) {
            return null;
        }
    }

    @Test
    public void selectionReachesViewportPaletteAndSurvivesOsc4Resets() {
        FakeSource source = new FakeSource();
        source.selectionColor = 0xff123456;
        source.palette[3 + 1] = 0xff010203;
        GhosttyViewport viewport = new GhosttyViewport(source, null);

        TerminalColors colors = viewport.getColors();
        Assert.assertEquals(0xff010203, colors.mCurrentColors[1]);
        Assert.assertEquals(0xff112233, colors.mCurrentColors[TextStyle.COLOR_INDEX_FOREGROUND]);
        Assert.assertEquals(0xff445566, colors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND]);
        Assert.assertEquals(0xff778899, colors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR]);
        Assert.assertEquals(0xff123456, colors.mCurrentColors[TextStyle.COLOR_INDEX_SELECTION]);

        source.palette[3 + 1] = 0xff0a0b0c;
        viewport.invalidate();
        TerminalColors reset = viewport.getColors();
        Assert.assertEquals(0xff0a0b0c, reset.mCurrentColors[1]);
        Assert.assertEquals(0xff112233, reset.mCurrentColors[TextStyle.COLOR_INDEX_FOREGROUND]);
        Assert.assertEquals(0xff123456, reset.mCurrentColors[TextStyle.COLOR_INDEX_SELECTION]);
    }

}
