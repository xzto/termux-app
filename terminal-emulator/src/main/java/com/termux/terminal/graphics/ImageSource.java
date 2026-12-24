package com.termux.terminal.graphics;

/** Lazy generation-keyed pixel source for the graphics layer. */
public interface ImageSource {
    /**
     * Returns a copied snapshot of the image's raw pixels for the exact generation,
     * or null if that generation no longer exists or would exceed maxBytes.
     * Implementations must not return pixels for a different generation.
     */
    ImagePixels fetchImage(int protocol, long imageId, long generation, int maxBytes);
}
