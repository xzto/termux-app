package com.termux.terminal.graphics;

import junit.framework.TestCase;

import static org.junit.Assert.assertThrows;

public class GraphicsFrameTest extends TestCase {
    private static ImagePlacement placement(long id) {
        return new ImagePlacement(ImagePlacement.PROTOCOL_KITTY, id, 1L, 0, 0, 0, 0,
            1, 1, 0, 0, 1, 1, 0, 0, 1, 1, 0, ImagePlacement.KittyKind.FIXED);
    }

    public void testDefensivelyCopiesPlacements() {
        ImagePlacement first = placement(1);
        ImagePlacement second = placement(2);
        ImagePlacement[] source = {first, second};
        GraphicsFrame frame = new GraphicsFrame(7L, 9L, -1L, source);

        source[0] = null;
        assertEquals(7L, frame.getPlacementsGeneration());
        assertEquals(9L, frame.getStorageGeneration());
        assertEquals(-1L, frame.getNextAnimationMs());
        assertEquals(2, frame.getPlacementCount());
        ImagePlacement[] copy = frame.getPlacements();
        assertSame(first, copy[0]);
        assertSame(second, copy[1]);

        copy[0] = null;
        assertSame(first, frame.getPlacements()[0]);
        assertEquals(-1L, new GraphicsFrame(0L, 0L, -1L, new ImagePlacement[0]).getNextAnimationMs());
        assertEquals(123L, new GraphicsFrame(0L, 0L, 123L, new ImagePlacement[0]).getNextAnimationMs());
    }

    public void testRejectsMalformedFrame() {
        assertThrows(IllegalArgumentException.class,
            () -> new GraphicsFrame(0L, 0L, -1L, null));
        assertThrows(IllegalArgumentException.class,
            () -> new GraphicsFrame(0L, 0L, -1L, new ImagePlacement[]{placement(1), null}));
        assertThrows(IllegalArgumentException.class,
            () -> new GraphicsFrame(0L, 0L, -2L, new ImagePlacement[0]));
        assertThrows(IllegalArgumentException.class,
            () -> new GraphicsFrame(0L, 0L, -1L, new ImagePlacement[GraphicsFrame.MAX_PLACEMENTS + 1]));

        ImagePlacement[] atCap = new ImagePlacement[GraphicsFrame.MAX_PLACEMENTS];
        for (int i = 0; i < atCap.length; i++) atCap[i] = placement(i + 1);
        assertEquals(GraphicsFrame.MAX_PLACEMENTS,
            new GraphicsFrame(0L, 0L, -1L, atCap).getPlacementCount());
    }

    public void testRejectsMalformedPlacementFields() {
        ImagePlacement.KittyKind kind = ImagePlacement.KittyKind.FIXED;
        assertThrows(IllegalArgumentException.class,
            () -> new ImagePlacement(-1, 1, 1, 0, 0, 0, 0, 1, 1, 0, 0, 1, 1, 0, 0, 1, 1, 0, kind));
        assertThrows(IllegalArgumentException.class,
            () -> new ImagePlacement(0, -1, 1, 0, 0, 0, 0, 1, 1, 0, 0, 1, 1, 0, 0, 1, 1, 0, kind));
        assertThrows(IllegalArgumentException.class,
            () -> new ImagePlacement(0, ImagePlacement.MAX_UINT32 + 1, 1, 0, 0, 0, 0,
                1, 1, 0, 0, 1, 1, 0, 0, 1, 1, 0, kind));
        assertThrows(IllegalArgumentException.class,
            () -> new ImagePlacement(0, 1, 1, 0, 0, 0, 0, 1, 1, 0, 0, 1, 1, 0, 0, 1, 1, 0, null));
        assertThrows(IllegalArgumentException.class,
            () -> new ImagePlacement(0, 1, 1, 0, 0, 0, 0, 1, 1, 0, 0, -1, 1, 0, 0, 1, 1, 0, kind));
    }
}
