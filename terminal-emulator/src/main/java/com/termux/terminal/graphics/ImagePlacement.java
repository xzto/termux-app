package com.termux.terminal.graphics;

/** Immutable geometry and identity of one render-state image placement. */
public final class ImagePlacement {
    public static final int PROTOCOL_KITTY = 0;
    public static final int LAYER_BELOW_BACKGROUND = 0;
    public static final int LAYER_BELOW_TEXT = 1;
    public static final int LAYER_ABOVE_TEXT = 2;
    public static final long MAX_UINT32 = 0xffffffffL;

    public enum KittyKind { VIRTUAL, RELATIVE, FIXED }

    private final int protocol;
    private final long imageId;
    private final long imageGeneration;
    private final int layer;
    private final int z;
    private final int viewportCol;
    private final int viewportRow;
    private final long gridCols;
    private final long gridRows;
    private final long cellOffsetX;
    private final long cellOffsetY;
    private final long pixelWidth;
    private final long pixelHeight;
    private final long sourceX;
    private final long sourceY;
    private final long sourceWidth;
    private final long sourceHeight;
    private final long kittyPlacementId;
    private final KittyKind kittyKind;

    public ImagePlacement(int protocol, long imageId, long imageGeneration, int layer, int z,
                          int viewportCol, int viewportRow, long gridCols, long gridRows,
                          long cellOffsetX, long cellOffsetY, long pixelWidth, long pixelHeight,
                          long sourceX, long sourceY, long sourceWidth, long sourceHeight,
                          long kittyPlacementId, KittyKind kittyKind) {
        if (protocol < 0) throw new IllegalArgumentException("Invalid protocol");
        if (kittyKind == null) throw new IllegalArgumentException("Invalid kitty kind");
        this.protocol = protocol;
        this.imageId = checkUint32("imageId", imageId);
        this.imageGeneration = imageGeneration;
        this.layer = layer;
        this.z = z;
        this.viewportCol = viewportCol;
        this.viewportRow = viewportRow;
        this.gridCols = checkUint32("gridCols", gridCols);
        this.gridRows = checkUint32("gridRows", gridRows);
        this.cellOffsetX = checkUint32("cellOffsetX", cellOffsetX);
        this.cellOffsetY = checkUint32("cellOffsetY", cellOffsetY);
        this.pixelWidth = checkUint32("pixelWidth", pixelWidth);
        this.pixelHeight = checkUint32("pixelHeight", pixelHeight);
        this.sourceX = checkUint32("sourceX", sourceX);
        this.sourceY = checkUint32("sourceY", sourceY);
        this.sourceWidth = checkUint32("sourceWidth", sourceWidth);
        this.sourceHeight = checkUint32("sourceHeight", sourceHeight);
        this.kittyPlacementId = checkUint32("kittyPlacementId", kittyPlacementId);
        this.kittyKind = kittyKind;
    }

    private static long checkUint32(String name, long value) {
        if (value < 0 || value > MAX_UINT32)
            throw new IllegalArgumentException(name + " out of uint32 range");
        return value;
    }

    public int getProtocol() { return protocol; }
    public long getImageId() { return imageId; }
    public long getImageGeneration() { return imageGeneration; }
    public int getLayer() { return layer; }
    public int getZ() { return z; }
    public int getViewportCol() { return viewportCol; }
    public int getViewportRow() { return viewportRow; }
    public long getGridCols() { return gridCols; }
    public long getGridRows() { return gridRows; }
    public long getCellOffsetX() { return cellOffsetX; }
    public long getCellOffsetY() { return cellOffsetY; }
    public long getPixelWidth() { return pixelWidth; }
    public long getPixelHeight() { return pixelHeight; }
    public long getSourceX() { return sourceX; }
    public long getSourceY() { return sourceY; }
    public long getSourceWidth() { return sourceWidth; }
    public long getSourceHeight() { return sourceHeight; }
    public long getKittyPlacementId() { return kittyPlacementId; }
    public KittyKind getKittyKind() { return kittyKind; }
}
