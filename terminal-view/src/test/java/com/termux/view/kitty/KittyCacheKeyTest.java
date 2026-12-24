package com.termux.view.kitty;

import com.termux.terminal.graphics.ImagePlacement;

import junit.framework.TestCase;

import static org.junit.Assert.assertThrows;

public class KittyCacheKeyTest extends TestCase {
    public void testEqualityUsesProtocolImageIdAndGeneration() {
        KittyCacheKey base = new KittyCacheKey(ImagePlacement.PROTOCOL_KITTY, 7L, 11L);
        assertEquals(base, new KittyCacheKey(ImagePlacement.PROTOCOL_KITTY, 7L, 11L));
        assertEquals(base.hashCode(),
            new KittyCacheKey(ImagePlacement.PROTOCOL_KITTY, 7L, 11L).hashCode());
        assertTrue(!base.equals(new KittyCacheKey(1, 7L, 11L)));
        assertTrue(!base.equals(new KittyCacheKey(ImagePlacement.PROTOCOL_KITTY, 8L, 11L)));
        assertTrue(!base.equals(new KittyCacheKey(ImagePlacement.PROTOCOL_KITTY, 7L, 12L)));
        assertTrue(!base.equals(null));
        assertTrue(!base.equals("key"));
        assertEquals(0, base.getProtocol());
        assertEquals(7L, base.getImageId());
        assertEquals(11L, base.getGeneration());
    }

    public void testKeyFromPlacement() {
        ImagePlacement placement = new ImagePlacement(ImagePlacement.PROTOCOL_KITTY, 42L, 9L, 1, 3,
            0, 0, 1, 1, 0, 0, 10, 10, 0, 0, 10, 10, 5, ImagePlacement.KittyKind.FIXED);
        assertEquals(new KittyCacheKey(ImagePlacement.PROTOCOL_KITTY, 42L, 9L),
            KittyCacheKey.from(placement));
        assertThrows(IllegalArgumentException.class, () -> KittyCacheKey.from(null));
    }

    public void testRejectsInvalidFields() {
        assertThrows(IllegalArgumentException.class, () -> new KittyCacheKey(-1, 1L, 1L));
        assertThrows(IllegalArgumentException.class, () -> new KittyCacheKey(0, -1L, 1L));
    }
}
