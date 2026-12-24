package com.termux.view;

import android.graphics.Canvas;

import com.termux.terminal.TerminalCellRow;
import com.termux.terminal.TerminalColors;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalRow;
import com.termux.terminal.TerminalViewport;
import com.termux.terminal.TextStyle;

import junit.framework.TestCase;

import java.lang.reflect.Proxy;

/** Regression tests for renderer row traversal and bounds. */
public class TerminalRendererTest extends TestCase {

    /** Non-zero normal style (indexed foreground 1, background 0). */
    private static final long STYLE = 1L << 40;

    private static TerminalViewport viewport(int columns, int rows, TerminalCellRow... cellRows) {
        TerminalColors colors = new TerminalColors();
        return (TerminalViewport) Proxy.newProxyInstance(
            TerminalViewport.class.getClassLoader(),
            new Class<?>[]{TerminalViewport.class},
            (proxy, method, args) -> {
                switch (method.getName()) {
                    case "getColumns": return columns;
                    case "getRows": return rows;
                    case "getRow":
                        int row = (Integer) args[0];
                        return row >= 0 && row < cellRows.length ? cellRows[row] : null;
                    case "getColors": return colors;
                    case "getCursorStyle": return TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK;
                    case "shouldCursorBeVisible": return false;
                    default:
                        Class<?> returnType = method.getReturnType();
                        if (returnType == boolean.class) return false;
                        if (returnType == int.class) return 0;
                        return null;
                }
            });
    }

    private static void render(TerminalViewport viewport) {
        new TerminalRenderer(12, null).render(viewport, new Canvas(), 0, -1, -1, -1, -1);
    }

    private static GhosttyLikeCellRow row(int columns, String text, long... styles) {
        if (styles.length == 0) {
            styles = new long[columns];
            java.util.Arrays.fill(styles, STYLE);
        }
        return new GhosttyLikeCellRow(text.toCharArray(), styles);
    }

    /**
     * Showcase #18 shape: a 66-column Ghostty row with 71 UTF-16 units. Ghostty stores each
     * regional indicator as a width-2 cell while WcWidth reports width 1, so the renderer's
     * column traversal reached column 64 with the char index already at 71.
     */
    public void testRenderGhosttyGraphemeRowDoesNotOverrun() {
        String family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66";
        String thumbs = "\uD83D\uDC4D\uD83C\uDFFD";
        String flag = "\uD83C\uDDFA\uD83C\uDDF8";
        String keycap = "1\u20E3";
        String heart = "\u2764\uFE0F";
        StringBuilder line = new StringBuilder("Emoji:       | ")
            .append(family).append(" | ")
            .append(thumbs).append(" | ")
            .append(flag).append(" | ")
            .append(keycap).append(" | ")
            .append(heart).append(" |");
        while (line.length() < 71) line.append(' ');
        assertEquals(71, line.length());
        render(viewport(66, 1, row(66, line.toString())));
    }

    public void testRenderEmptyAndTruncatedRowsDoNotOverrun() {
        render(viewport(8, 2,
            row(8, ""),
            new GhosttyLikeCellRow(new char[0], 8, filledStyles(8))));
    }

    public void testRenderTrailingCombiningAndUnpairedSurrogateDoesNotOverrun() {
        render(viewport(2, 2,
            row(2, "a\u0301"),
            row(2, "a\uD83D")));
    }

    public void testRenderLastColumnWideCharDoesNotOverrun() {
        render(viewport(3, 2,
            row(3, "ab\u4e2d"),
            row(3, "a\u4e2d")));
    }

    public void testRenderFullWidthMultiCodepointGraphemeRowDoesNotOverrun() {
        String family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66";
        StringBuilder line = new StringBuilder(family);
        while (line.length() < 19) line.append(' ');
        render(viewport(10, 1, row(10, line.toString())));
    }

    public void testRenderBitmapRowWithTruncatedTextDoesNotOverrun() {
        long bitmap = TextStyle.encodeTerminalBitmap(1, 0, 0);
        render(viewport(4, 1, row(4, "a", bitmap, bitmap, bitmap, bitmap)));
    }

    public void testRenderJavaTerminalRowStillRenders() {
        TerminalRow line = new TerminalRow(4, STYLE);
        line.setChar(0, 'a', STYLE);
        line.setChar(1, 'b', STYLE);
        line.setChar(2, '\u4e2d', STYLE);
        line.setChar(3, 'd', STYLE);
        render(viewport(4, 1, line));
    }

    private static long[] filledStyles(int columns) {
        long[] styles = new long[columns];
        java.util.Arrays.fill(styles, STYLE);
        return styles;
    }

    private static final class GhosttyLikeCellRow implements TerminalCellRow {
        private final char[] text;
        private final int spaceUsed;
        private final long[] styles;

        GhosttyLikeCellRow(char[] text, long[] styles) {
            this(text, text.length, styles);
        }

        GhosttyLikeCellRow(char[] text, int spaceUsed, long[] styles) {
            this.text = text;
            this.spaceUsed = spaceUsed;
            this.styles = styles;
        }

        @Override public char[] getText() { return text; }
        @Override public int getSpaceUsed() { return spaceUsed; }
        @Override public long getStyle(int column) { return styles[column]; }
        @Override public boolean isLineWrapped() { return false; }
    }
}
