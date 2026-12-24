package com.termux.view.kitty;

import junit.framework.TestCase;

public class KittyImageCacheTest extends TestCase {
    public void testUnpremultiplyUndoesKittyPremultiplication() {
        // (255, 128, 0) alpha 128 premultiplies to 0x80804000 in KittyPixelConverter.
        int[] argb = {0x80804000, 0xFFFFFFFF, 0x00000000, 0x01010101};
        KittyImageCache.unpremultiplyForCreateBitmap(argb);
        assertEquals(0x80FF8000, argb[0]);
        assertEquals(0xFFFFFFFF, argb[1]);
        assertEquals(0x00000000, argb[2]);
        assertEquals(0x01FFFFFF, argb[3]);
    }

    public void testUnpremultiplyRoundTripsEveryPremultipliedChannel() {
        for (int alpha = 1; alpha <= 255; alpha++) {
            for (int premul = 0; premul <= alpha; premul++) {
                int pixel = alpha << 24 | premul << 16 | premul << 8 | premul;
                int[] argb = {pixel};
                KittyImageCache.unpremultiplyForCreateBitmap(argb);
                int channel = (argb[0] >>> 16) & 0xff;
                assertTrue(channel >= 0 && channel <= 255);
                assertEquals(premul, (channel * alpha + 127) / 255);
                assertEquals(alpha, argb[0] >>> 24);
            }
        }
    }

    public void testDefaultBudget() {
        assertEquals(16 * 1024 * 1024, KittyImageCache.DEFAULT_MAX_BYTES);
    }
}
