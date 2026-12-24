package com.termux.terminal.graphics;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** Validated, clipped and stably sorted (layer, z) draw list for one viewport. */
public final class KittyDrawList {
    private static final KittyDrawList EMPTY = new KittyDrawList(Collections.<Entry>emptyList());

    private final List<Entry> entries;

    private KittyDrawList(List<Entry> entries) {
        this.entries = entries;
    }

    /**
     * Builds a draw list against a viewport whose top-left pixel is (0, 0).
     * Unsupported protocols, stale placements (no generation) and malformed
     * placements are skipped; extreme coordinates are clipped with long math.
     */
    public static KittyDrawList build(GraphicsFrame frame, int viewportColumns, int viewportRows,
                                      int cellWidth, int cellHeight) {
        if (frame == null) throw new IllegalArgumentException("Invalid frame");
        if (cellWidth <= 0 || cellHeight <= 0 || viewportColumns < 0 || viewportRows < 0)
            throw new IllegalArgumentException("Invalid viewport metrics");
        if (viewportColumns == 0 || viewportRows == 0) return EMPTY;
        long clipRightBound = (long) viewportColumns * cellWidth;
        long clipBottomBound = (long) viewportRows * cellHeight;
        if (clipRightBound > Integer.MAX_VALUE || clipBottomBound > Integer.MAX_VALUE)
            throw new IllegalArgumentException("Viewport pixel size overflow");

        List<Entry> entries = new ArrayList<>();
        for (ImagePlacement placement : frame.getPlacements()) {
            Entry entry = clip(placement, clipRightBound, clipBottomBound, cellWidth, cellHeight);
            if (entry != null) entries.add(entry);
        }
        if (entries.isEmpty()) return EMPTY;
        Collections.sort(entries, ENTRY_ORDER);
        return new KittyDrawList(Collections.unmodifiableList(entries));
    }

    private static Entry clip(ImagePlacement p, long clipWidth, long clipHeight,
                              int cellWidth, int cellHeight) {
        if (p.getProtocol() != ImagePlacement.PROTOCOL_KITTY) return null;
        int layer = p.getLayer();
        if (layer < ImagePlacement.LAYER_BELOW_BACKGROUND || layer > ImagePlacement.LAYER_ABOVE_TEXT)
            return null;
        if (p.getImageGeneration() == 0) return null; // no stored pixels / stale generation
        if (p.getGridCols() == 0 || p.getGridRows() == 0) return null;
        long pixelWidth = p.getPixelWidth();
        long pixelHeight = p.getPixelHeight();
        if (pixelWidth == 0 || pixelHeight == 0) return null;
        long sourceWidth = p.getSourceWidth();
        long sourceHeight = p.getSourceHeight();
        if (sourceWidth == 0 || sourceHeight == 0) return null;
        long sourceX = p.getSourceX();
        long sourceY = p.getSourceY();
        if (sourceX + sourceWidth > ImagePixels.MAX_DIMENSION ||
            sourceY + sourceHeight > ImagePixels.MAX_DIMENSION)
            return null;

        long left = (long) p.getViewportCol() * cellWidth + p.getCellOffsetX();
        long top = (long) p.getViewportRow() * cellHeight + p.getCellOffsetY();
        long right = left + pixelWidth;
        long bottom = top + pixelHeight;

        long clippedLeft = Math.max(0L, left);
        long clippedTop = Math.max(0L, top);
        long clippedRight = Math.min(clipWidth, right);
        long clippedBottom = Math.min(clipHeight, bottom);
        if (clippedLeft >= clippedRight || clippedTop >= clippedBottom) return null;

        long sourceLeft = sourceX + mapFloor(clippedLeft - left, sourceWidth, pixelWidth);
        long sourceTop = sourceY + mapFloor(clippedTop - top, sourceHeight, pixelHeight);
        long sourceRight = sourceX + mapCeil(clippedRight - left, sourceWidth, pixelWidth);
        long sourceBottom = sourceY + mapCeil(clippedBottom - top, sourceHeight, pixelHeight);
        long sourceRightBound = sourceX + sourceWidth;
        long sourceBottomBound = sourceY + sourceHeight;
        if (sourceRight > sourceRightBound) sourceRight = sourceRightBound;
        if (sourceBottom > sourceBottomBound) sourceBottom = sourceBottomBound;
        if (sourceLeft >= sourceRight || sourceTop >= sourceBottom) return null;

        return new Entry(p,
            (int) clippedLeft, (int) clippedTop,
            (int) (clippedRight - clippedLeft), (int) (clippedBottom - clippedTop),
            (int) sourceLeft, (int) sourceTop,
            (int) (sourceRight - sourceLeft), (int) (sourceBottom - sourceTop));
    }

    // delta <= pixelSize and sourceSize <= MAX_DIMENSION, so the products fit in long.
    private static long mapFloor(long delta, long sourceSize, long pixelSize) {
        return (delta * sourceSize) / pixelSize;
    }

    private static long mapCeil(long delta, long sourceSize, long pixelSize) {
        return (delta * sourceSize + pixelSize - 1) / pixelSize;
    }

    public List<Entry> getEntries() {
        return entries;
    }

    public int size() {
        return entries.size();
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    private static final Comparator<Entry> ENTRY_ORDER = new Comparator<Entry>() {
        @Override
        public int compare(Entry a, Entry b) {
            int byLayer = Integer.compare(a.placement.getLayer(), b.placement.getLayer());
            return byLayer != 0 ? byLayer : Integer.compare(a.placement.getZ(), b.placement.getZ());
        }
    };

    /** One clipped placement with source and destination rectangles in pixels. */
    public static final class Entry {
        private final ImagePlacement placement;
        private final int destLeft;
        private final int destTop;
        private final int destWidth;
        private final int destHeight;
        private final int sourceLeft;
        private final int sourceTop;
        private final int sourceWidth;
        private final int sourceHeight;

        Entry(ImagePlacement placement, int destLeft, int destTop, int destWidth, int destHeight,
              int sourceLeft, int sourceTop, int sourceWidth, int sourceHeight) {
            this.placement = placement;
            this.destLeft = destLeft;
            this.destTop = destTop;
            this.destWidth = destWidth;
            this.destHeight = destHeight;
            this.sourceLeft = sourceLeft;
            this.sourceTop = sourceTop;
            this.sourceWidth = sourceWidth;
            this.sourceHeight = sourceHeight;
        }

        public ImagePlacement getPlacement() { return placement; }
        public int getLayer() { return placement.getLayer(); }
        public int getZ() { return placement.getZ(); }
        public int getDestLeft() { return destLeft; }
        public int getDestTop() { return destTop; }
        public int getDestWidth() { return destWidth; }
        public int getDestHeight() { return destHeight; }
        public int getSourceLeft() { return sourceLeft; }
        public int getSourceTop() { return sourceTop; }
        public int getSourceWidth() { return sourceWidth; }
        public int getSourceHeight() { return sourceHeight; }
    }
}
