package com.termux.view.kitty;

import com.termux.terminal.graphics.ImagePlacement;

/** Identity of one cached Kitty image generation; placement geometry and cell metrics are excluded. */
public final class KittyCacheKey {
    private final int protocol;
    private final long imageId;
    private final long generation;

    public KittyCacheKey(int protocol, long imageId, long generation) {
        if (protocol < 0 || imageId < 0) throw new IllegalArgumentException("Invalid cache key");
        this.protocol = protocol;
        this.imageId = imageId;
        this.generation = generation;
    }

    public static KittyCacheKey from(ImagePlacement placement) {
        if (placement == null) throw new IllegalArgumentException("Invalid placement");
        return new KittyCacheKey(placement.getProtocol(), placement.getImageId(),
            placement.getImageGeneration());
    }

    public int getProtocol() { return protocol; }

    public long getImageId() { return imageId; }

    public long getGeneration() { return generation; }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof KittyCacheKey)) return false;
        KittyCacheKey key = (KittyCacheKey) other;
        return protocol == key.protocol && imageId == key.imageId
            && generation == key.generation;
    }

    @Override
    public int hashCode() {
        int result = protocol;
        result = 31 * result + (int) (imageId ^ (imageId >>> 32));
        result = 31 * result + (int) (generation ^ (generation >>> 32));
        return result;
    }

    @Override
    public String toString() {
        return "KittyCacheKey{" + protocol + "," + imageId + "," + generation + "}";
    }
}
