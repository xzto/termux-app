package com.termux.view;

import com.termux.terminal.TerminalConstants;

import android.graphics.Canvas;
import android.graphics.Paint;

import com.termux.terminal.TerminalCellRow;
import com.termux.terminal.TerminalColorScheme;
import com.termux.terminal.TerminalColors;
import com.termux.terminal.TerminalViewport;
import com.termux.terminal.TextStyle;
import com.termux.terminal.WcWidth;
import com.termux.terminal.graphics.GraphicsFrame;
import com.termux.terminal.graphics.ImageFormat;
import com.termux.terminal.graphics.ImagePixels;
import com.termux.terminal.graphics.ImagePlacement;
import com.termux.terminal.graphics.ImageSource;

import junit.framework.TestCase;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Regression tests for renderer row traversal and bounds. */
public class TerminalRendererTest extends TestCase {

    /** Non-zero normal style (indexed foreground 1, background 0). */
    private static final long STYLE = 1L << 40;

    private static TerminalViewport viewport(int columns, int rows, TerminalCellRow... cellRows) {
        return viewport(columns, rows, false, cellRows);
    }

    private static TerminalViewport viewport(int columns, int rows, boolean cursorVisible,
                                             TerminalCellRow... cellRows) {
        return viewport(columns, rows, cursorVisible, TerminalConstants.CURSOR_STYLE_BLOCK,
            new TerminalColors(), cellRows);
    }

    private static TerminalViewport viewport(int columns, int rows, boolean cursorVisible,
                                             int cursorStyle, TerminalColors colors,
                                             TerminalCellRow... cellRows) {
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
                    case "getCursorStyle": return cursorStyle;
                    case "shouldCursorBeVisible": return cursorVisible;
                    default:
                        Class<?> returnType = method.getReturnType();
                        if (returnType == boolean.class) return false;
                        if (returnType == int.class) return 0;
                        return null;
                }
            });
    }

    /** Paint metrics come from stubbed Android classes on the JVM; override them for layout tests. */
    private static TerminalRenderer rendererWithMetrics(float fontWidth, int lineSpacing, int ascent) {
        TerminalRenderer renderer = new TerminalRenderer(12, null);
        try {
            setField(renderer, "mFontWidth", fontWidth);
            setField(renderer, "mFontLineSpacing", lineSpacing);
            setField(renderer, "mFontLineSpacingAndAscent", lineSpacing + ascent);
            float[] asciiMeasures = (float[]) getField(renderer, "asciiMeasures");
            Arrays.fill(asciiMeasures, fontWidth);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
        return renderer;
    }

    private static void setField(Object target, String name, Object value) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Object getField(Object target, String name) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static void render(TerminalViewport viewport) {
        new TerminalRenderer(12, null).render(viewport, new Canvas(), 0, -1, -1, -1, -1);
    }

    private static ImagePlacement placement(int layer, int col, int row) {
        return new ImagePlacement(ImagePlacement.PROTOCOL_KITTY, 1L, 1L, layer, 0,
            col, row, 1, 1, 0, 0, 4, 4, 0, 0, 1, 1, 0, ImagePlacement.KittyKind.FIXED);
    }

    private static final class RecordingCanvas extends Canvas {
        final StringBuilder drawnText = new StringBuilder();
        final List<String> runs = new ArrayList<>();
        final List<Float> runX = new ArrayList<>();

        private void record(char[] text, int index, int count, float x) {
            drawnText.append(text, index, count);
            runs.add(new String(text, index, count));
            runX.add(x);
        }

        @Override
        public void drawText(char[] text, int index, int count, float x, float y, Paint paint) {
            record(text, index, count, x);
        }

        @Override
        public void drawTextRun(char[] text, int index, int count, int contextIndex,
                                int contextCount, float x, float y, boolean isRtl, Paint paint) {
            record(text, index, count, x);
        }
    }

    private static final class RecordingPaint extends Paint {
        int color;

        @Override public void setColor(int color) { this.color = color; }
        @Override public int getColor() { return color; }
    }

    private static final class ColorRecordingCanvas extends Canvas {
        final List<Integer> rectColors = new ArrayList<>();
        final List<Integer> textColors = new ArrayList<>();

        @Override
        public void drawRect(float left, float top, float right, float bottom, Paint paint) {
            rectColors.add(paint.getColor());
        }

        @Override
        public void drawText(char[] text, int index, int count, float x, float y, Paint paint) {
            textColors.add(paint.getColor());
        }

        @Override
        public void drawTextRun(char[] text, int index, int count, int contextIndex,
                                int contextCount, float x, float y, boolean isRtl, Paint paint) {
            textColors.add(paint.getColor());
        }
    }

    public void testRenderSkipsKittyPlaceholderGlyphButDrawsOtherText() {
        char[] placeholder = Character.toChars(0x10EEEE);
        String text = new String(placeholder) + "a";
        RecordingCanvas canvas = new RecordingCanvas();
        new TerminalRenderer(12, null).render(
            viewport(4, 1, row(4, text)), canvas, 0, -1, -1, -1, -1);
        assertEquals("a", canvas.drawnText.toString());
    }

    private static final class TranslateRecordingCanvas extends Canvas {
        final List<Float> translateY = new ArrayList<>();

        @Override
        public void translate(float dx, float dy) {
            translateY.add(dy);
        }
    }

    public void testKittyLayerTranslationUsesTopInsetOnlyWhenScrolled() {
        GraphicsFrame frame = new GraphicsFrame(1L, 1L, -1L, new ImagePlacement[]{
            placement(ImagePlacement.LAYER_BELOW_BACKGROUND, 0, 0),
            placement(ImagePlacement.LAYER_BELOW_TEXT, 1, 0),
            placement(ImagePlacement.LAYER_ABOVE_TEXT, 2, 0)
        });
        TerminalRenderer renderer = rendererWithMetrics(8f, 16, -4);
        for (int topRow : new int[]{0, -3}) {
            TranslateRecordingCanvas canvas = new TranslateRecordingCanvas();
            renderer.render(viewport(4, 2, row(4, "abcd"), row(4, "efgh")),
                canvas, topRow, -1, -1, -1, -1, frame, null);
            assertEquals(3, canvas.translateY.size());
            for (float y : canvas.translateY) assertEquals(12f, y, 0.001f);
        }
    }

    public void testKittyBelowTextSplitDoesNotDoubleDrawText() {
        GraphicsFrame frame = new GraphicsFrame(1L, 1L, -1L,
            new ImagePlacement[]{placement(ImagePlacement.LAYER_BELOW_TEXT, 1, 0)});
        RecordingCanvas canvas = new RecordingCanvas();
        rendererWithMetrics(8f, 16, -4).render(viewport(4, 1, row(4, "abcd")), canvas,
            0, -1, -1, -1, -1, frame, null);
        assertEquals("abcd", canvas.drawnText.toString());
    }

    public void testRenderSkipsKittyPlaceholderWithCursorAndSelection() {
        String text = new String(Character.toChars(0x10EEEE)) + "a";
        RecordingCanvas canvas = new RecordingCanvas();
        rendererWithMetrics(8f, 16, -4).render(
            viewport(4, 1, true, row(4, text)), canvas, 0, 0, 0, 0, 1, null, null);
        assertEquals("a", canvas.drawnText.toString());
    }

    public void testRenderKittyLayersAndScrollDoNotThrow() {
        GraphicsFrame frame = new GraphicsFrame(1L, 1L, -1L, new ImagePlacement[]{
            placement(ImagePlacement.LAYER_BELOW_BACKGROUND, 0, 0),
            placement(ImagePlacement.LAYER_BELOW_TEXT, 1, 0),
            placement(ImagePlacement.LAYER_ABOVE_TEXT, 2, 0)
        });
        ImageSource source = (protocol, imageId, generation, maxBytes) ->
            new ImagePixels(1, 1, ImageFormat.RGB, new byte[]{1, 2, 3});
        TerminalRenderer renderer = new TerminalRenderer(12, null);
        renderer.render(viewport(4, 2, row(4, "abcd"), row(4, "efgh")),
            new Canvas(), -1, -1, -1, -1, -1, frame, source);
        renderer.clearGraphics();
    }

    private static GhosttyLikeCellRow row(int columns, String text, long... styles) {
        if (styles.length == 0) styles = filledStyles(columns);
        List<String> cellTexts = new ArrayList<>();
        List<Integer> cellWidths = new ArrayList<>();
        for (int index = 0; index < text.length(); ) {
            int charCount = Character.isHighSurrogate(text.charAt(index))
                && index + 1 < text.length() && Character.isLowSurrogate(text.charAt(index + 1)) ? 2 : 1;
            int codePoint = charCount == 2
                ? Character.toCodePoint(text.charAt(index), text.charAt(index + 1)) : text.charAt(index);
            int width = WcWidth.width(codePoint);
            String cellText = text.substring(index, index + charCount);
            if (width <= 0 && !cellTexts.isEmpty()) {
                int last = cellTexts.size() - 1;
                cellTexts.set(last, cellTexts.get(last) + cellText);
            } else {
                cellTexts.add(cellText);
                cellWidths.add(width > 0 ? width : 1);
            }
            index += charCount;
        }
        return rowFromCells(columns, styles, cellTexts, cellWidths);
    }

    private static GhosttyLikeCellRow rowFromCells(int columns, long[] styles,
                                                   List<String> cellTexts, List<Integer> cellWidths) {
        if (styles.length == 0) styles = filledStyles(columns);
        StringBuilder text = new StringBuilder();
        int[] columnStarts = new int[columns];
        int[] widths = new int[columns];
        int column = 0;
        for (int i = 0; i < cellTexts.size() && column < columns; i++) {
            int width = Math.max(1, cellWidths.get(i));
            int boundedWidth = Math.min(width, columns - column);
            int start = text.length();
            text.append(cellTexts.get(i));
            columnStarts[column] = start;
            widths[column] = boundedWidth;
            column++;
            if (boundedWidth == 2 && column < columns) {
                columnStarts[column] = start;
                widths[column] = 0;
                column++;
            }
        }
        while (column < columns) {
            columnStarts[column] = text.length();
            widths[column] = 1;
            column++;
        }
        return new GhosttyLikeCellRow(text.toString().toCharArray(), styles, columnStarts, widths);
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

    public void testRenderRegionalIndicatorCellUsesColumnMap() {
        String flag = "\uD83C\uDDFA\uD83C\uDDF8";
        long secondStyle = 2L << 40;
        long[] styles = filledStyles(6);
        styles[0] = STYLE;
        styles[1] = secondStyle;
        styles[2] = secondStyle;
        GhosttyLikeCellRow row = rowFromCells(6, styles,
            Arrays.asList(flag, "A", "B", "C"), Arrays.asList(2, 1, 1, 1));
        assertEquals(2, row.getColumnWidth(0));
        assertEquals(0, row.getColumnWidth(1));
        assertEquals(0, row.findStartOfColumn(0));
        assertEquals(0, row.findStartOfColumn(1));
        assertEquals(flag.length(), row.findStartOfColumn(2));

        RecordingCanvas canvas = new RecordingCanvas();
        new TerminalRenderer(12, null).render(viewport(6, 1, row), canvas, 0, -1, -1, -1, -1);
        assertEquals(flag, canvas.runs.get(0));
        assertEquals(0f, canvas.runX.get(0), 0.001f);
        assertEquals(flag + "ABC", canvas.drawnText.toString());
    }

    public void testRenderCompactCombiningAndSurrogateCellsAlignRuns() {
        String keycap = "1\u20E3";
        String emoji = "\uD83D\uDE00";
        long secondStyle = 2L << 40;
        long[] styles = filledStyles(5);
        styles[4] = secondStyle;
        GhosttyLikeCellRow row = rowFromCells(5, styles,
            Arrays.asList(keycap, emoji, "X"), Arrays.asList(2, 2, 1));
        assertEquals(2, row.getColumnWidth(0));
        assertEquals(0, row.getColumnWidth(1));
        assertEquals(2, row.getColumnWidth(2));
        assertEquals(0, row.getColumnWidth(3));
        assertEquals(keycap.length() + emoji.length(), row.findStartOfColumn(4));

        RecordingCanvas canvas = new RecordingCanvas();
        rendererWithMetrics(8f, 16, -4).render(viewport(5, 1, row), canvas, 0, -1, -1, -1, -1);
        assertEquals(keycap + emoji + "X", canvas.drawnText.toString());
        int xRun = canvas.runs.indexOf("X");
        assertTrue(xRun >= 0);
        assertEquals(4 * 8f, canvas.runX.get(xRun), 0.001f);
    }

    public void testRenderExplicitWideCellAtLastColumnIsClamped() {
        GhosttyLikeCellRow row = new GhosttyLikeCellRow("ab\u4e2d".toCharArray(), filledStyles(3),
            new int[]{0, 1, 2}, new int[]{1, 1, 2});
        RecordingCanvas canvas = new RecordingCanvas();
        new TerminalRenderer(12, null).render(viewport(3, 1, row), canvas, 0, -1, -1, -1, -1);
        assertEquals("ab\u4e2d", canvas.drawnText.toString());
    }

    public void testRenderCompactPlaceholderRowKeepsFollowingColumnAlignment() {
        String placeholder = new String(Character.toChars(0x10EEEE));
        GhosttyLikeCellRow row = rowFromCells(4, filledStyles(4),
            Arrays.asList(placeholder, "x"), Arrays.asList(2, 1));
        RecordingCanvas canvas = new RecordingCanvas();
        rendererWithMetrics(8f, 16, -4).render(viewport(4, 1, row), canvas, 0, -1, -1, -1, -1);
        assertEquals("x", canvas.drawnText.toString());
        int xRun = canvas.runs.indexOf("x");
        assertTrue(xRun >= 0);
        assertEquals(2 * 8f, canvas.runX.get(xRun), 0.001f);
    }

    public void testRenderWideRowColumnLookupsStayLinear() {
        String flag = "\uD83C\uDDFA\uD83C\uDDF8";
        String keycap = "1\u20E3";
        String surrogate = new String(Character.toChars(0x1D11E));
        GhosttyLikeCellRow row = rowFromCells(12, filledStyles(12),
            Arrays.asList(flag, keycap, surrogate, "a", "\u4e2d", "b", "c", "d", "e"),
            Arrays.asList(2, 2, 1, 1, 2, 1, 1, 1, 1));
        RecordingCanvas canvas = new RecordingCanvas();
        rendererWithMetrics(8f, 16, -4).render(viewport(12, 1, row), canvas, 0, -1, -1, -1, -1);
        assertEquals(flag + keycap + surrogate + "a\u4e2dbcde", canvas.drawnText.toString());
        assertEquals(9, row.getColumnWidthCalls);
        assertTrue("findStartOfColumn calls=" + row.findStartOfColumnCalls,
            row.findStartOfColumnCalls <= 10);
    }

    private static final int SELECTION_BLUE = 0xff004488;

    private static long truecolorStyle(int foreground, int background, int effect) {
        long style = effect & 0x1ffL;
        style |= (1L << 9) | (((long) (foreground & 0xffffff)) << 40);
        style |= (1L << 10) | (((long) (background & 0xffffff)) << 16);
        return style;
    }

    private static TerminalColors colorsWith(int foreground, int background, int cursor,
                                             int selection) {
        TerminalColors colors = new TerminalColors();
        colors.mCurrentColors[TextStyle.COLOR_INDEX_FOREGROUND] = foreground;
        colors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND] = background;
        colors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR] = cursor;
        colors.mCurrentColors[TextStyle.COLOR_INDEX_SELECTION] = selection;
        return colors;
    }

    private static TerminalRenderer rendererWithRecordingPaint() {
        TerminalRenderer renderer = rendererWithMetrics(8f, 16, -4);
        try {
            setField(renderer, "mTextPaint", new RecordingPaint());
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
        return renderer;
    }

    private static int selectionForeground(int foreground, int selection) {
        if (TerminalColors.getContrastRatio(foreground, selection) >= 4.5) return foreground;
        return TerminalColors.getContrastRatio(0xff000000, selection)
            >= TerminalColors.getContrastRatio(0xffffffff, selection)
            ? 0xff000000 : 0xffffffff;
    }

    private static ColorRecordingCanvas renderSelected(int selection, long style) {
        TerminalColors colors = colorsWith(0xffffffff, 0xff000000, 0xff00ff00, selection);
        ColorRecordingCanvas canvas = new ColorRecordingCanvas();
        rendererWithRecordingPaint().render(
            viewport(1, 1, false, TerminalConstants.CURSOR_STYLE_BLOCK, colors,
                row(1, "a", style)),
            canvas, 0, 0, 0, 0, 0);
        return canvas;
    }

    public void testSelectionBackgroundOverridesTruecolorCellBackground() {
        int cellBackground = 0xff112233;
        ColorRecordingCanvas canvas = renderSelected(SELECTION_BLUE,
            truecolorStyle(0xffffffff, cellBackground, 0));
        assertTrue(canvas.rectColors.contains(SELECTION_BLUE));
        assertFalse(canvas.rectColors.contains(cellBackground));
        assertFalse(canvas.textColors.isEmpty());
        assertEquals(0xffffffff, canvas.textColors.get(0).intValue());
    }

    public void testSelectionOverridesInverseBackgroundAndUsesSwappedForegroundForContrast() {
        int cellForeground = 0xffffffff;
        int cellBackground = 0xff112233;
        ColorRecordingCanvas canvas = renderSelected(SELECTION_BLUE,
            truecolorStyle(cellForeground, cellBackground, TextStyle.CHARACTER_ATTRIBUTE_INVERSE));
        assertTrue(canvas.rectColors.contains(SELECTION_BLUE));
        assertFalse(canvas.rectColors.contains(cellForeground));
        assertFalse(canvas.rectColors.contains(cellBackground));
        assertEquals(selectionForeground(cellBackground, SELECTION_BLUE),
            canvas.textColors.get(0).intValue());
    }

    public void testSelectionForegroundContrastFallbackAndPreservation() {
        // Low contrast on a mid-tone selection falls back to black.
        ColorRecordingCanvas midTone = renderSelected(0xff808080,
            truecolorStyle(0xff999999, 0xff000000, 0));
        assertTrue(TerminalColors.getContrastRatio(0xff999999, 0xff808080) < 4.5);
        assertEquals(0xff000000, midTone.textColors.get(0).intValue());

        // Low contrast on a dark selection falls back to white.
        ColorRecordingCanvas dark = renderSelected(0xff101010,
            truecolorStyle(0xff202020, 0xff000000, 0));
        assertTrue(TerminalColors.getContrastRatio(0xff202020, 0xff101010) < 4.5);
        assertEquals(0xffffffff, dark.textColors.get(0).intValue());

        // A foreground with at least 4.5 contrast is preserved, even when not black/white.
        ColorRecordingCanvas preserved = renderSelected(0xff101010,
            truecolorStyle(0xff00ff00, 0xff000000, 0));
        assertTrue(TerminalColors.getContrastRatio(0xff00ff00, 0xff101010) >= 4.5);
        assertEquals(0xff00ff00, preserved.textColors.get(0).intValue());
    }

    public void testBlockCursorOverridesSelectionWhileNonBlockCursorKeepsIt() {
        TerminalColors colors = colorsWith(0xffffffff, 0xff000000, 0xff00ff00, 0xffff0000);
        colors.mCurrentColors[0] = 0xff000000;
        colors.mCurrentColors[1] = 0xff0000ff;

        ColorRecordingCanvas block = new ColorRecordingCanvas();
        rendererWithRecordingPaint().render(
            viewport(1, 1, true, TerminalConstants.CURSOR_STYLE_BLOCK, colors,
                row(1, "a", STYLE)),
            block, 0, 0, 0, 0, 0);
        assertTrue(block.rectColors.contains(0xff00ff00));
        assertFalse(block.rectColors.contains(0xffff0000));

        ColorRecordingCanvas underline = new ColorRecordingCanvas();
        rendererWithRecordingPaint().render(
            viewport(1, 1, true, TerminalConstants.CURSOR_STYLE_UNDERLINE, colors,
                row(1, "a", STYLE)),
            underline, 0, 0, 0, 0, 0);
        assertTrue(underline.rectColors.contains(0xffff0000));
        assertTrue(underline.rectColors.contains(0xff00ff00));
        assertEquals(selectionForeground(0xff0000ff, 0xffff0000),
            underline.textColors.get(0).intValue());
    }

    public void testDerivedDefaultSelectionReachesRenderer() {
        TerminalColors colors = new TerminalColors();
        int selection = TerminalColorScheme.deriveSelectionColor(
            colors.mCurrentColors[TextStyle.COLOR_INDEX_FOREGROUND],
            colors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND]);
        assertEquals(0xff4d4d4d, selection);
        assertEquals(selection, colors.mCurrentColors[TextStyle.COLOR_INDEX_SELECTION]);

        ColorRecordingCanvas canvas = new ColorRecordingCanvas();
        rendererWithRecordingPaint().render(
            viewport(1, 1, false, TerminalConstants.CURSOR_STYLE_BLOCK, colors,
                row(1, "a", STYLE)),
            canvas, 0, 0, 0, 0, 0);
        assertTrue(canvas.rectColors.contains(selection));
        assertEquals(selectionForeground(colors.mCurrentColors[1], selection),
            canvas.textColors.get(0).intValue());
    }

    private static long[] filledStyles(int columns) {
        long[] styles = new long[columns];
        java.util.Arrays.fill(styles, STYLE);
        return styles;
    }

    private static int[] filledOnes(int columns) {
        int[] widths = new int[columns];
        java.util.Arrays.fill(widths, 1);
        return widths;
    }

    private static final class GhosttyLikeCellRow implements TerminalCellRow {
        private final char[] text;
        private final int spaceUsed;
        private final long[] styles;
        private final int[] columnStarts;
        private final int[] columnWidths;
        int getColumnWidthCalls;
        int findStartOfColumnCalls;

        GhosttyLikeCellRow(char[] text, int spaceUsed, long[] styles) {
            this(text, spaceUsed, styles, new int[styles.length], filledOnes(styles.length));
        }

        GhosttyLikeCellRow(char[] text, long[] styles, int[] columnStarts, int[] columnWidths) {
            this(text, text.length, styles, columnStarts, columnWidths);
        }

        private GhosttyLikeCellRow(char[] text, int spaceUsed, long[] styles,
                                   int[] columnStarts, int[] columnWidths) {
            this.text = text;
            this.spaceUsed = spaceUsed;
            this.styles = styles;
            this.columnStarts = columnStarts;
            this.columnWidths = columnWidths;
        }

        @Override public char[] getText() { return text; }
        @Override public int getSpaceUsed() { return spaceUsed; }
        @Override public long getStyle(int column) { return styles[column]; }
        @Override public int getColumnWidth(int column) {
            getColumnWidthCalls++;
            return column < 0 || column >= columnWidths.length ? 0 : columnWidths[column];
        }
        @Override public int findStartOfColumn(int column) {
            findStartOfColumnCalls++;
            if (column < 0) return 0;
            if (column >= columnStarts.length) return spaceUsed;
            return columnStarts[column];
        }
        @Override public boolean isLineWrapped() { return false; }
    }
}
