package com.termux.view;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Build;

import com.termux.terminal.TerminalBitmap;
import com.termux.terminal.TerminalCellRow;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalViewport;
import com.termux.terminal.TextStyle;
import com.termux.terminal.graphics.GraphicsFrame;
import com.termux.terminal.graphics.ImagePlacement;
import com.termux.terminal.graphics.ImageSource;
import com.termux.terminal.graphics.KittyDrawList;
import com.termux.view.kitty.KittyImageCache;
import com.termux.view.kitty.KittyLayerRenderer;

/**
 * Renderer of a {@link TerminalViewport} into a {@link Canvas}.
 * <p/>
 * Saves font metrics, so needs to be recreated each time the typeface or font size changes.
 */
public final class TerminalRenderer {

    final int mTextSize;
    final Typeface mTypeface;
    private final Paint mTextPaint = new Paint();

    /** The width of a single mono spaced character obtained by {@link Paint#measureText(String)} on a single 'X'. */
    final float mFontWidth;
    /** The {@link Paint#getFontSpacing()}. See http://www.fampennings.nl/maarten/android/08numgrid/font.png */
    final int mFontLineSpacing;
    /** The {@link Paint#ascent()}. See http://www.fampennings.nl/maarten/android/08numgrid/font.png */
    private final int mFontAscent;
    /** The {@link #mFontLineSpacing} + {@link #mFontAscent}. */
    final int mFontLineSpacingAndAscent;


    /*
     * Reusable variables are defined so that new instances are not created/calculated for
     * each cell/loop and instead setter methods can be called on a single instance before use to
     * increase performance and reduce garbage collection.
     */

    /**
     * Reusable bitmap {@link Rect} variables on which {@link Rect#set(int, int, int, int)} method
     * can be called for reuse.
     */
    private final Rect mReusableBitmapSrcRect = new Rect();
    private final RectF mReusableBitmapDestRect = new RectF();

    /**
     * Reusable bitmap {@link Paint} variable on which {@link Paint#setColor(int)} method
     * can be called for reuse.
     */
    private final Paint mReusableBitmapOverlayPaint = new Paint();
    private final float mBitmapCursorUnderlineHeight;
    private final float mBitmapCursorBarWidth;

    private final float[] asciiMeasures = new float[127];

    private static final int PASS_ALL = 0;
    private static final int PASS_BACKGROUND = 1;
    private static final int PASS_TEXT = 2;
    private static final int KITTY_PLACEHOLDER_CODE_POINT = 0x10EEEE;

    private final KittyImageCache mKittyImageCache = new KittyImageCache();
    private final KittyLayerRenderer mKittyLayerRenderer = new KittyLayerRenderer();

    public TerminalRenderer(int textSize, Typeface typeface) {
        mTextSize = textSize;
        mTypeface = typeface;

        mTextPaint.setTypeface(typeface);
        mTextPaint.setAntiAlias(true);
        mTextPaint.setTextSize(textSize);

        mFontLineSpacing = (int) Math.ceil(mTextPaint.getFontSpacing());
        mFontAscent = (int) Math.ceil(mTextPaint.ascent());
        mFontLineSpacingAndAscent = mFontLineSpacing + mFontAscent;
        mFontWidth = mTextPaint.measureText("X");

        mBitmapCursorUnderlineHeight = Math.max(2.f, mFontLineSpacing / 12.f);
        mBitmapCursorBarWidth = Math.max(2.f, mFontWidth / 12.f);

        StringBuilder sb = new StringBuilder(" ");
        for (int i = 0; i < asciiMeasures.length; i++) {
            sb.setCharAt(0, (char) i);
            asciiMeasures[i] = mTextPaint.measureText(sb, 0, 1);
        }
    }

    /** Render the terminal to a canvas with at a specified row scroll, and an optional rectangular selection. */
    public final void render(TerminalViewport viewport, Canvas canvas, int topRow,
                             int selectionY1, int selectionY2, int selectionX1, int selectionX2) {
        render(viewport, canvas, topRow, selectionY1, selectionY2, selectionX1, selectionX2,
            null, null);
    }

    /** Render the terminal and any prepared Kitty graphics frame. */
    public final void render(TerminalViewport viewport, Canvas canvas, int topRow,
                             int selectionY1, int selectionY2, int selectionX1, int selectionX2,
                             GraphicsFrame graphicsFrame, ImageSource imageSource) {
        KittyDrawList drawList = buildKittyDrawList(viewport, graphicsFrame);
        boolean hasBelowText = false;
        if (drawList != null) {
            for (KittyDrawList.Entry entry : drawList.getEntries()) {
                if (entry.getLayer() == ImagePlacement.LAYER_BELOW_TEXT) {
                    hasBelowText = true;
                    break;
                }
            }
        }
        drawKittyLayer(canvas, drawList, ImagePlacement.LAYER_BELOW_BACKGROUND, imageSource);
        if (hasBelowText) {
            renderRows(viewport, canvas, topRow, selectionY1, selectionY2, selectionX1, selectionX2,
                PASS_BACKGROUND);
            drawKittyLayer(canvas, drawList, ImagePlacement.LAYER_BELOW_TEXT, imageSource);
            renderRows(viewport, canvas, topRow, selectionY1, selectionY2, selectionX1, selectionX2,
                PASS_TEXT);
        } else {
            renderRows(viewport, canvas, topRow, selectionY1, selectionY2, selectionX1, selectionX2,
                PASS_ALL);
        }
        drawKittyLayer(canvas, drawList, ImagePlacement.LAYER_ABOVE_TEXT, imageSource);
    }

    /** Clears cached Kitty bitmaps; call on session switch or view teardown. */
    public void clearGraphics() {
        mKittyImageCache.clear();
    }

    private KittyDrawList buildKittyDrawList(TerminalViewport viewport, GraphicsFrame graphicsFrame) {
        if (graphicsFrame == null) return null;
        int cellWidth = (int) mFontWidth;
        int cellHeight = mFontLineSpacing;
        int columns = viewport.getColumns();
        int rows = viewport.getRows();
        if (cellWidth <= 0 || cellHeight <= 0 || columns <= 0 || rows <= 0) return null;
        mKittyImageCache.prune(graphicsFrame);
        return KittyDrawList.build(graphicsFrame, columns, rows, cellWidth, cellHeight);
    }

    private void drawKittyLayer(Canvas canvas, KittyDrawList drawList, int layer,
                                ImageSource imageSource) {
        if (drawList == null || drawList.isEmpty()) return;
        boolean hasLayer = false;
        for (KittyDrawList.Entry entry : drawList.getEntries()) {
            if (entry.getLayer() == layer) {
                hasLayer = true;
                break;
            }
        }
        if (!hasLayer) return;
        canvas.save();
        // Placements are viewport-relative (scroll is already included); rows start at the font top inset.
        canvas.translate(0f, mFontLineSpacingAndAscent);
        mKittyLayerRenderer.drawLayer(canvas, drawList, layer, mKittyImageCache, imageSource);
        canvas.restore();
    }

    private void renderRows(TerminalViewport viewport, Canvas canvas, int topRow,
                            int selectionY1, int selectionY2, int selectionX1, int selectionX2,
                            int pass) {
        final boolean reverseVideo = viewport.isReverseVideo();
        final int endRow = topRow + viewport.getRows();
        final int columns = viewport.getColumns();
        final int cursorCol = viewport.getCursorCol();
        final int cursorRow = viewport.getCursorRow();
        final boolean cursorVisible = viewport.shouldCursorBeVisible();
        final int[] palette = viewport.getColors().mCurrentColors;
        final int cursorShape = viewport.getCursorStyle();

        if (reverseVideo && pass != PASS_TEXT)
            canvas.drawColor(palette[TextStyle.COLOR_INDEX_FOREGROUND], PorterDuff.Mode.SRC);

        float heightOffset = mFontLineSpacingAndAscent;
        for (int row = topRow; row < endRow; row++) {
            heightOffset += mFontLineSpacing;

            final int cursorX = (row == cursorRow && cursorVisible) ? cursorCol : -1;
            int selx1 = -1, selx2 = -1;
            if (row >= selectionY1 && row <= selectionY2) {
                if (row == selectionY1) selx1 = selectionX1;
                selx2 = (row == selectionY2) ? selectionX2 : columns;
            }

            TerminalCellRow lineObject = viewport.getRow(row);
            if (lineObject == null) continue;
            final char[] line = lineObject.getText();
            if (line == null) continue;
            final int charsUsedInLine = Math.min(lineObject.getSpaceUsed(), line.length);

            long lastRunStyle = 0;
            boolean lastRunInsideCursor = false;
            boolean lastRunInsideSelection = false;
            int lastRunStartColumn = -1;
            int lastRunStartIndex = 0;
            boolean lastRunFontWidthMismatch = false;
            int currentCharIndex = lineObject.findStartOfColumn(0);
            if (currentCharIndex < 0) currentCharIndex = 0;
            if (currentCharIndex > charsUsedInLine) currentCharIndex = charsUsedInLine;
            float measuredWidthForRun = 0.f;
            int column = 0;

            while (column < columns) {
                int cellWidth = lineObject.getColumnWidth(column);
                if (cellWidth <= 0) {
                    // Trailing half of a wide cell: its text is drawn with the leading cell.
                    column++;
                    if (column < columns) {
                        currentCharIndex = lineObject.findStartOfColumn(column);
                        if (currentCharIndex < 0) currentCharIndex = 0;
                        if (currentCharIndex > charsUsedInLine) currentCharIndex = charsUsedInLine;
                    }
                    continue;
                }
                cellWidth = Math.min(cellWidth, columns - column);

                final int startIndex = currentCharIndex;
                final int nextColumn = column + cellWidth;
                int endIndex = lineObject.findStartOfColumn(nextColumn);
                if (endIndex < startIndex) endIndex = startIndex;
                if (endIndex > charsUsedInLine) endIndex = charsUsedInLine;
                final int cellChars = endIndex - startIndex;
                final int codePoint = cellChars > 0 ? codePointAt(line, startIndex, endIndex) : 0;
                final long style = lineObject.getStyle(column);

                if (TextStyle.isTerminalBitmap(style)) {
                    // If transitioning from text cells to bitmap, flush the pending text run
                    // for text on the left of the bitmap.
                    if (lastRunStartColumn >= 0 && column != lastRunStartColumn) {
                        final int columnWidthSinceLastRun = column - lastRunStartColumn;
                        final int charsSinceLastRun = Math.max(0, startIndex - lastRunStartIndex);
                        int cursorColor = lastRunInsideCursor ? palette[TextStyle.COLOR_INDEX_CURSOR] : 0;
                        boolean invertCursorTextColor = lastRunInsideCursor && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK;
                        drawTextRun(canvas, line, palette, heightOffset, lastRunStartColumn, columnWidthSinceLastRun,
                            lastRunStartIndex, charsSinceLastRun, measuredWidthForRun,
                            cursorColor, cursorShape, lastRunStyle,
                            reverseVideo || invertCursorTextColor || lastRunInsideSelection, pass);
                    }

                    // Batch draw contiguous cells belonging to the same terminal bitmap row
                    // (same bitmap num and Y, and X incremented by 1) by drawing one wider src/dst
                    // rect and making a single call to `drawBitmap()` instead of one draw call
                    // per cell.
                    final int bitmapNum = TextStyle.getTerminalBitmapNum(style);
                    final int bitmapY = TextStyle.getTerminalBitmapY(style);
                    int expectedBitmapX = TextStyle.getTerminalBitmapX(style);

                    final int bitmapRunStartColumn = column;
                    int bitmapRunEndColumn = column;

                    while (bitmapRunEndColumn < columns) {
                        if (lineObject.getColumnWidth(bitmapRunEndColumn) <= 0) break;
                        final long candidateStyle = lineObject.getStyle(bitmapRunEndColumn);
                        if (!TextStyle.isTerminalBitmap(candidateStyle)) break;
                        if (TextStyle.getTerminalBitmapNum(candidateStyle) != bitmapNum ||
                            TextStyle.getTerminalBitmapY(candidateStyle) != bitmapY ||
                            TextStyle.getTerminalBitmapX(candidateStyle) != expectedBitmapX) {
                            break;
                        }

                        bitmapRunEndColumn++;
                        expectedBitmapX++;
                    }

                    // Draw the batched bitmap slice spanning (bitmapRunStartColumn, bitmapRunEndColumn).
                    final float bitmapTop = heightOffset - mFontLineSpacing;
                    if (pass != PASS_BACKGROUND) {
                        final TerminalBitmap terminalBitmap = viewport.getTerminalBitmap(style);
                        final Bitmap bitmap = terminalBitmap != null ? terminalBitmap.getBitmap() : null;
                        if (bitmap != null && !bitmap.isRecycled()) {
                            viewport.setSixelRect(style, terminalBitmap, mReusableBitmapSrcRect);

                            final int runColumns = bitmapRunEndColumn - bitmapRunStartColumn;
                            final int srcCellWidth = mReusableBitmapSrcRect.width();
                            mReusableBitmapSrcRect.right += (runColumns - 1) * srcCellWidth;

                            mReusableBitmapDestRect.set(
                                bitmapRunStartColumn * mFontWidth,
                                bitmapTop,
                                bitmapRunEndColumn * mFontWidth,
                                bitmapTop + mFontLineSpacing
                            );
                            canvas.drawBitmap(bitmap, mReusableBitmapSrcRect, mReusableBitmapDestRect, null);
                        }

                        // Draw selection and cursor overlays across the bitmap cells even if bitmap is unavailable.
                        drawBitmapOverlayRange(
                            canvas, palette, cursorShape, cursorX, selx1, selx2,
                            bitmapTop, bitmapRunStartColumn, bitmapRunEndColumn
                        );
                    }

                    // Reset text run state to begin after the bitmap run.
                    column = bitmapRunEndColumn;
                    int nextStart = lineObject.findStartOfColumn(column);
                    if (nextStart < 0) nextStart = 0;
                    if (nextStart > charsUsedInLine) nextStart = charsUsedInLine;
                    currentCharIndex = nextStart;

                    measuredWidthForRun = 0.f;
                    lastRunStyle = 0;
                    lastRunInsideCursor = false;
                    lastRunInsideSelection = false;
                    lastRunStartColumn = column;
                    lastRunStartIndex = currentCharIndex;
                    lastRunFontWidthMismatch = false;
                    continue;
                }

                final boolean insideCursor = (cursorX == column || (cellWidth == 2 && cursorX == column + 1));
                final boolean insideSelection = column >= selx1 && column <= selx2;

                if (codePoint == KITTY_PLACEHOLDER_CODE_POINT) {
                    if (lastRunStartColumn >= 0 && column != lastRunStartColumn) {
                        final int columnWidthSinceLastRun = column - lastRunStartColumn;
                        final int charsSinceLastRun = Math.max(0, startIndex - lastRunStartIndex);
                        int cursorColor = lastRunInsideCursor ? palette[TextStyle.COLOR_INDEX_CURSOR] : 0;
                        boolean invertCursorTextColor = lastRunInsideCursor && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK;
                        drawTextRun(canvas, line, palette, heightOffset, lastRunStartColumn, columnWidthSinceLastRun,
                            lastRunStartIndex, charsSinceLastRun, measuredWidthForRun,
                            cursorColor, cursorShape, lastRunStyle,
                            reverseVideo || invertCursorTextColor || lastRunInsideSelection, pass);
                    }
                    int cursorColor = insideCursor ? palette[TextStyle.COLOR_INDEX_CURSOR] : 0;
                    boolean invertCursorTextColor = insideCursor && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK;
                    drawTextRun(canvas, line, palette, heightOffset, column, cellWidth,
                        startIndex, 0, cellWidth * mFontWidth,
                        cursorColor, cursorShape, style,
                        reverseVideo || invertCursorTextColor || insideSelection, pass);
                    measuredWidthForRun = 0.f;
                    lastRunStyle = 0;
                    lastRunInsideCursor = false;
                    lastRunInsideSelection = false;
                    lastRunStartColumn = nextColumn;
                    lastRunStartIndex = endIndex;
                    lastRunFontWidthMismatch = false;
                    column = nextColumn;
                    currentCharIndex = endIndex;
                    continue;
                }

                // Check if the measured text width for this cell is not the same as that expected by its
                // terminal column width. This could happen for some fonts which are not truly monospace,
                // or for more exotic cells such as smileys which android font renders at a different width.
                // If this is detected, we draw this cell scaled to match its terminal width.
                final float measuredCellWidth;
                if (cellChars == 0) {
                    measuredCellWidth = cellWidth * mFontWidth;
                } else if (cellChars == 1 && codePoint < asciiMeasures.length) {
                    measuredCellWidth = asciiMeasures[codePoint];
                } else {
                    measuredCellWidth = mTextPaint.measureText(line, startIndex, cellChars);
                }
                final boolean fontWidthMismatch = cellChars > 0
                    && Math.abs(measuredCellWidth / mFontWidth - cellWidth) > 0.01;

                if (style != lastRunStyle || insideCursor != lastRunInsideCursor || insideSelection != lastRunInsideSelection || fontWidthMismatch || lastRunFontWidthMismatch) {
                    if (lastRunStartColumn < 0 || column == 0 || column == lastRunStartColumn) {
                        // Skip first column as there is nothing to draw, just record the current style.
                    } else {
                        final int columnWidthSinceLastRun = column - lastRunStartColumn;
                        final int charsSinceLastRun = Math.max(0, startIndex - lastRunStartIndex);
                        int cursorColor = lastRunInsideCursor ? palette[TextStyle.COLOR_INDEX_CURSOR] : 0;
                        boolean invertCursorTextColor = lastRunInsideCursor && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK;
                        drawTextRun(canvas, line, palette, heightOffset, lastRunStartColumn, columnWidthSinceLastRun,
                            lastRunStartIndex, charsSinceLastRun, measuredWidthForRun,
                            cursorColor, cursorShape, lastRunStyle,
                            reverseVideo || invertCursorTextColor || lastRunInsideSelection, pass);
                    }
                    measuredWidthForRun = 0.f;
                    lastRunStyle = style;
                    lastRunInsideCursor = insideCursor;
                    lastRunInsideSelection = insideSelection;
                    lastRunStartColumn = column;
                    lastRunStartIndex = startIndex;
                    lastRunFontWidthMismatch = fontWidthMismatch;
                }
                measuredWidthForRun += measuredCellWidth;
                column = nextColumn;
                currentCharIndex = endIndex;
            }

            // Skip trailing text run flush if the row ended on a bitmap run.
            final int endColumn = Math.min(column, columns);
            if (lastRunStartColumn < 0 || lastRunStartColumn >= endColumn) continue;

            final int columnWidthSinceLastRun = endColumn - lastRunStartColumn;
            final int charsSinceLastRun = Math.max(0, currentCharIndex - lastRunStartIndex);
            int cursorColor = lastRunInsideCursor ? palette[TextStyle.COLOR_INDEX_CURSOR] : 0;
            boolean invertCursorTextColor = lastRunInsideCursor && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK;
            drawTextRun(canvas, line, palette, heightOffset, lastRunStartColumn, columnWidthSinceLastRun, lastRunStartIndex, charsSinceLastRun,
                measuredWidthForRun, cursorColor, cursorShape, lastRunStyle,
                reverseVideo || invertCursorTextColor || lastRunInsideSelection, pass);
        }
    }

    private void drawTextRun(Canvas canvas, char[] text, int[] palette, float y, int startColumn, int runWidthColumns,
                             int startCharIndex, int runWidthChars, float mes, int cursor, int cursorStyle,
                             long textStyle, boolean reverseVideo, int pass) {
        int foreColor = TextStyle.decodeForeColor(textStyle);
        final int effect = TextStyle.decodeEffect(textStyle);
        int backColor = TextStyle.decodeBackColor(textStyle);
        final boolean bold = (effect & (TextStyle.CHARACTER_ATTRIBUTE_BOLD | TextStyle.CHARACTER_ATTRIBUTE_BLINK)) != 0;
        final boolean underline = (effect & TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE) != 0;
        final boolean italic = (effect & TextStyle.CHARACTER_ATTRIBUTE_ITALIC) != 0;
        final boolean strikeThrough = (effect & TextStyle.CHARACTER_ATTRIBUTE_STRIKETHROUGH) != 0;
        final boolean dim = (effect & TextStyle.CHARACTER_ATTRIBUTE_DIM) != 0;

        if ((foreColor & 0xff000000) != 0xff000000) {
            // Let bold have bright colors if applicable (one of the first 8):
            if (bold && foreColor >= 0 && foreColor < 8) foreColor += 8;
            foreColor = palette[foreColor];
        }

        if ((backColor & 0xff000000) != 0xff000000) {
            backColor = palette[backColor];
        }

        // Reverse video here if _one and only one_ of the reverse flags are set:
        final boolean reverseVideoHere = reverseVideo ^ (effect & (TextStyle.CHARACTER_ATTRIBUTE_INVERSE)) != 0;
        if (reverseVideoHere) {
            int tmp = foreColor;
            foreColor = backColor;
            backColor = tmp;
        }

        float left = startColumn * mFontWidth;
        float right = left + runWidthColumns * mFontWidth;

        mes = mes / mFontWidth;
        boolean savedMatrix = false;
        if (Math.abs(mes - runWidthColumns) > 0.01) {
            canvas.save();
            canvas.scale(runWidthColumns / mes, 1.f);
            left *= mes / runWidthColumns;
            right *= mes / runWidthColumns;
            savedMatrix = true;
        }

        if (pass != PASS_TEXT && backColor != palette[TextStyle.COLOR_INDEX_BACKGROUND]) {
            // Only draw non-default background.
            mTextPaint.setColor(backColor);
            canvas.drawRect(left, y - mFontLineSpacingAndAscent + mFontAscent, right, y, mTextPaint);
        }

        if (pass != PASS_BACKGROUND && cursor != 0) {
            mTextPaint.setColor(cursor);
            float cursorHeight = mFontLineSpacingAndAscent - mFontAscent;
            if (cursorStyle == TerminalEmulator.TERMINAL_CURSOR_STYLE_UNDERLINE) cursorHeight /= 4.f;
            else if (cursorStyle == TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR) right -= (((right - left) * 3) / 4.f);
            canvas.drawRect(left, y - cursorHeight, right, y, mTextPaint);
        }

        if (pass != PASS_BACKGROUND && runWidthChars > 0 && (effect & TextStyle.CHARACTER_ATTRIBUTE_INVISIBLE) == 0) {
            if (dim) {
                int red = (0xFF & (foreColor >> 16));
                int green = (0xFF & (foreColor >> 8));
                int blue = (0xFF & foreColor);
                // Dim color handling used by libvte which in turn took it from xterm
                // (https://bug735245.bugzilla-attachments.gnome.org/attachment.cgi?id=284267):
                red = red * 2 / 3;
                green = green * 2 / 3;
                blue = blue * 2 / 3;
                foreColor = 0xFF000000 + (red << 16) + (green << 8) + blue;
            }

            mTextPaint.setFakeBoldText(bold);
            mTextPaint.setUnderlineText(underline);
            mTextPaint.setTextSkewX(italic ? -0.35f : 0.f);
            mTextPaint.setStrikeThruText(strikeThrough);
            mTextPaint.setColor(foreColor);

            // The text alignment is the default Paint.Align.LEFT.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                canvas.drawTextRun(text, startCharIndex, runWidthChars, startCharIndex, runWidthChars, left, y - mFontLineSpacingAndAscent, false, mTextPaint);
            } else {
                canvas.drawText(text, startCharIndex, runWidthChars, left, y - mFontLineSpacingAndAscent, mTextPaint);
            }
        }

        if (savedMatrix) canvas.restore();
    }


    private static int codePointAt(char[] line, int index, int limit) {
        char first = line[index];
        return Character.isHighSurrogate(first) && index + 1 < limit
            && Character.isLowSurrogate(line[index + 1])
            ? Character.toCodePoint(first, line[index + 1]) : first;
    }


    /** Draw semi-transparent selection and cursor overlays over a contiguous range of bitmap cells. */
    private void drawBitmapOverlayRange(Canvas canvas, int[] palette, int cursorShape, int cursorX,
                                        int selx1, int selx2, float top, int startColumn, int endColumn) {
        final boolean runContainsCursor = cursorX >= startColumn && cursorX < endColumn;
        final boolean runContainsSelection = selx2 >= startColumn && selx1 < endColumn;
        if (!runContainsCursor && !runContainsSelection) return;

        final float bottom = top + mFontLineSpacing;

        // Batch contiguous selected bitmap columns into a single rectangle.
        if (runContainsSelection) {
            final int clampedSelStart = Math.max(startColumn, selx1);
            final int clampedSelEnd = Math.min(endColumn - 1, selx2);
            if (clampedSelStart <= clampedSelEnd) {
                mReusableBitmapOverlayPaint.setColor((palette[TextStyle.COLOR_INDEX_FOREGROUND] & 0x00FFFFFF) | 0x60000000);
                canvas.drawRect(
                    clampedSelStart * mFontWidth,
                    top,
                    (clampedSelEnd + 1) * mFontWidth,
                    bottom,
                    mReusableBitmapOverlayPaint
                );
            }
        }

        // Draw cursor overlay, use full-cell block if cursor overlaps an active selection.
        if (runContainsCursor) {
            final boolean cursorInsideSelection = cursorX >= selx1 && cursorX <= selx2;
            mReusableBitmapOverlayPaint.setColor((palette[TextStyle.COLOR_INDEX_CURSOR] & 0x00FFFFFF) | 0x60000000);
            final float left = cursorX * mFontWidth;
            final float right = left + mFontWidth;
            if (!cursorInsideSelection && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_UNDERLINE) {
                canvas.drawRect(left, bottom - mBitmapCursorUnderlineHeight, right, bottom, mReusableBitmapOverlayPaint);
            } else if (!cursorInsideSelection && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR) {
                canvas.drawRect(left, top, left + mBitmapCursorBarWidth, bottom, mReusableBitmapOverlayPaint);
            } else {
                canvas.drawRect(left, top, right, bottom, mReusableBitmapOverlayPaint);
            }
        }
    }

    public float getFontWidth() {
        return mFontWidth;
    }

    public int getFontLineSpacing() {
        return mFontLineSpacing;
    }
}
