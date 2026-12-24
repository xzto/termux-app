package com.termux.view.kitty;

import com.termux.terminal.graphics.GraphicsFrame;
import com.termux.terminal.graphics.ImagePlacement;
import com.termux.terminal.graphics.KittyDrawList;

import junit.framework.TestCase;

public class KittyLayerRendererTest extends TestCase {
    private static KittyDrawList.Entry entry(int viewportCol, int viewportRow,
                                             long pixelWidth, long pixelHeight,
                                             long sourceX, long sourceY,
                                             long sourceWidth, long sourceHeight) {
        ImagePlacement placement = new ImagePlacement(ImagePlacement.PROTOCOL_KITTY, 1L, 1L,
            0, 0, viewportCol, viewportRow, 1, 1, 0, 0, pixelWidth, pixelHeight,
            sourceX, sourceY, sourceWidth, sourceHeight, 0, ImagePlacement.KittyKind.FIXED);
        GraphicsFrame frame = new GraphicsFrame(1L, 1L, -1L,
            new ImagePlacement[]{placement});
        KittyDrawList list = KittyDrawList.build(frame, 10, 10, 10, 10);
        assertEquals(1, list.size());
        return list.getEntries().get(0);
    }

    public void testFitsBitmapChecksSourceBounds() {
        KittyDrawList.Entry clipped = entry(0, 0, 10, 10, 0, 0, 10, 10);
        assertTrue(KittyLayerRenderer.fitsBitmap(clipped, 10, 10));
        assertTrue(KittyLayerRenderer.fitsBitmap(clipped, 20, 20));
        assertFalse(KittyLayerRenderer.fitsBitmap(clipped, 9, 10));
        assertFalse(KittyLayerRenderer.fitsBitmap(clipped, 10, 9));
        assertFalse(KittyLayerRenderer.fitsBitmap(null, 10, 10));
        assertFalse(KittyLayerRenderer.fitsBitmap(clipped, 0, 10));
        assertFalse(KittyLayerRenderer.fitsBitmap(clipped, 10, 0));
    }

    public void testFitsBitmapUsesClippedSourceCrop() {
        // Negative origin clips only the destination and crops source from pixel 5.
        GraphicsFrame frame = new GraphicsFrame(1L, 1L, -1L, new ImagePlacement[]{
            new ImagePlacement(ImagePlacement.PROTOCOL_KITTY, 1L, 1L, 0, 0, -1, 0,
                1, 1, 0, 0, 20, 10, 0, 0, 10, 10, 0, ImagePlacement.KittyKind.FIXED)
        });
        KittyDrawList list = KittyDrawList.build(frame, 10, 1, 10, 10);
        KittyDrawList.Entry clipped = list.getEntries().get(0);
        assertEquals(5, clipped.getSourceLeft());
        assertEquals(5, clipped.getSourceWidth());
        assertTrue(KittyLayerRenderer.fitsBitmap(clipped, 10, 10));
        assertFalse(KittyLayerRenderer.fitsBitmap(clipped, 9, 10));
    }

    public void testFitsBitmapHandlesExtremeDestinationWithoutOverflow() {
        ImagePlacement placement = new ImagePlacement(ImagePlacement.PROTOCOL_KITTY, 1L, 1L,
            0, 0, 40000, 0, 1, 1, 0, 0, 4096, 1, 0, 0, 1, 1, 0, ImagePlacement.KittyKind.FIXED);
        GraphicsFrame frame = new GraphicsFrame(1L, 1L, -1L,
            new ImagePlacement[]{placement});
        // viewportColumns * cellWidth = 2000050000, still within int range.
        KittyDrawList list = KittyDrawList.build(frame, 40001, 1, 50000, 10);
        KittyDrawList.Entry clipped = list.getEntries().get(0);
        assertEquals(2000000000, clipped.getDestLeft());
        assertTrue(KittyLayerRenderer.fitsBitmap(clipped, 1, 1));
    }
}
