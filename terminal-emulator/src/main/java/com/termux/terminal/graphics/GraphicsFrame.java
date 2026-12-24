package com.termux.terminal.graphics;

/** Immutable copy of the native graphics render state for one prepared frame. */
public final class GraphicsFrame {
    public static final int MAX_PLACEMENTS = 2048;

    private final long placementsGeneration;
    private final long storageGeneration;
    private final long nextAnimationMs;
    private final ImagePlacement[] placements;

    public GraphicsFrame(long placementsGeneration, long storageGeneration, long nextAnimationMs,
                         ImagePlacement[] placements) {
        if (nextAnimationMs < -1) throw new IllegalArgumentException("Invalid next animation time");
        if (placements == null || placements.length > MAX_PLACEMENTS)
            throw new IllegalArgumentException("Invalid placement count");
        ImagePlacement[] copy = placements.clone();
        for (ImagePlacement placement : copy) {
            if (placement == null) throw new IllegalArgumentException("Null placement");
        }
        this.placementsGeneration = placementsGeneration;
        this.storageGeneration = storageGeneration;
        this.nextAnimationMs = nextAnimationMs;
        this.placements = copy;
    }

    public long getPlacementsGeneration() { return placementsGeneration; }
    public long getStorageGeneration() { return storageGeneration; }
    public long getNextAnimationMs() { return nextAnimationMs; }
    public int getPlacementCount() { return placements.length; }

    public ImagePlacement[] getPlacements() {
        return placements.clone();
    }
}
