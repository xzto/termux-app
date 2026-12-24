package com.termux.terminal.graphics;

import junit.framework.TestCase;

import java.util.List;

import static org.junit.Assert.assertThrows;

public class KittyDrawListTest extends TestCase {
    private static ImagePlacement placement(long id, int layer, int z, int col, int row,
                                            long pixelWidth, long pixelHeight,
                                            long sourceX, long sourceY,
                                            long sourceWidth, long sourceHeight) {
        return raw(id, ImagePlacement.PROTOCOL_KITTY, 42L, layer, z, col, row,
            1, 1, 0, 0, pixelWidth, pixelHeight, sourceX, sourceY, sourceWidth, sourceHeight);
    }

    private static ImagePlacement raw(long id, int protocol, long generation, int layer, int z,
                                      int col, int row, long gridCols, long gridRows,
                                      long cellOffsetX, long cellOffsetY,
                                      long pixelWidth, long pixelHeight,
                                      long sourceX, long sourceY,
                                      long sourceWidth, long sourceHeight) {
        return new ImagePlacement(protocol, id, generation, layer, z, col, row, gridCols, gridRows,
            cellOffsetX, cellOffsetY, pixelWidth, pixelHeight, sourceX, sourceY, sourceWidth, sourceHeight,
            0, ImagePlacement.KittyKind.FIXED);
    }

    public void testSortsByLayerThenZStably() {
        ImagePlacement p1 = placement(1, 1, 5, 0, 0, 10, 10, 0, 0, 10, 10);
        ImagePlacement p2 = placement(2, 0, 2, 0, 0, 10, 10, 0, 0, 10, 10);
        ImagePlacement p3 = placement(3, 0, -3, 0, 0, 10, 10, 0, 0, 10, 10);
        ImagePlacement p4 = placement(4, 1, Integer.MIN_VALUE, 0, 0, 10, 10, 0, 0, 10, 10);
        ImagePlacement p5 = placement(5, 1, Integer.MIN_VALUE, 0, 0, 10, 10, 0, 0, 10, 10);
        ImagePlacement p6 = placement(6, 0, 2, 0, 0, 10, 10, 0, 0, 10, 10);
        ImagePlacement p7 = placement(7, 2, Integer.MAX_VALUE, 0, 0, 10, 10, 0, 0, 10, 10);
        ImagePlacement p8 = placement(8, 2, Integer.MIN_VALUE, 0, 0, 10, 10, 0, 0, 10, 10);
        GraphicsFrame frame = new GraphicsFrame(1L, 1L, -1L,
            new ImagePlacement[]{p1, p2, p3, p4, p5, p6, p7, p8});

        KittyDrawList list = KittyDrawList.build(frame, 20, 10, 10, 10);
        long[] expectedIds = {3, 2, 6, 4, 5, 1, 8, 7};
        assertEquals(expectedIds.length, list.size());
        List<KittyDrawList.Entry> entries = list.getEntries();
        for (int i = 0; i < expectedIds.length; i++) {
            assertEquals(expectedIds[i], entries.get(i).getPlacement().getImageId());
        }
        assertSame(p2, entries.get(1).getPlacement());
        assertSame(p6, entries.get(2).getPlacement());
        assertSame(p4, entries.get(3).getPlacement());
        assertSame(p5, entries.get(4).getPlacement());
        assertThrows(UnsupportedOperationException.class, () -> entries.add(entries.get(0)));
    }

    public void testClipsNegativeOriginAndCropsSource() {
        GraphicsFrame frame = new GraphicsFrame(1L, 1L, -1L,
            new ImagePlacement[]{placement(1, 0, 0, -2, -1, 32, 32, 0, 0, 32, 32)});
        KittyDrawList list = KittyDrawList.build(frame, 10, 5, 8, 16);
        assertEquals(1, list.size());
        KittyDrawList.Entry entry = list.getEntries().get(0);
        assertEquals(0, entry.getDestLeft());
        assertEquals(0, entry.getDestTop());
        assertEquals(16, entry.getDestWidth());
        assertEquals(16, entry.getDestHeight());
        assertEquals(16, entry.getSourceLeft());
        assertEquals(16, entry.getSourceTop());
        assertEquals(16, entry.getSourceWidth());
        assertEquals(16, entry.getSourceHeight());
    }

    public void testClipsRightAndBottomWithSourceScaling() {
        GraphicsFrame frame = new GraphicsFrame(1L, 1L, -1L,
            new ImagePlacement[]{placement(1, 0, 0, 8, 8, 40, 40, 10, 20, 20, 10)});
        KittyDrawList list = KittyDrawList.build(frame, 10, 10, 10, 10);
        KittyDrawList.Entry entry = list.getEntries().get(0);
        assertEquals(80, entry.getDestLeft());
        assertEquals(80, entry.getDestTop());
        assertEquals(20, entry.getDestWidth());
        assertEquals(20, entry.getDestHeight());
        assertEquals(10, entry.getSourceLeft());
        assertEquals(20, entry.getSourceTop());
        assertEquals(10, entry.getSourceWidth());
        assertEquals(5, entry.getSourceHeight());
    }

    public void testFloorStartAndCeilEndForSourceCrop() {
        GraphicsFrame frame = new GraphicsFrame(1L, 1L, -1L,
            new ImagePlacement[]{placement(1, 0, 0, -1, 0, 10, 1, 5, 0, 3, 1)});
        KittyDrawList list = KittyDrawList.build(frame, 4, 1, 1, 1);
        KittyDrawList.Entry entry = list.getEntries().get(0);
        assertEquals(0, entry.getDestLeft());
        assertEquals(4, entry.getDestWidth());
        assertEquals(5, entry.getSourceLeft());
        assertEquals(2, entry.getSourceWidth());
        assertEquals(1, entry.getDestHeight());
        assertEquals(1, entry.getSourceHeight());
    }

    public void testAppliesCellOffsets() {
        ImagePlacement p = new ImagePlacement(ImagePlacement.PROTOCOL_KITTY, 1, 42, 1, 0,
            1, 2, 1, 1, 3, 7, 10, 10, 0, 0, 10, 10, 0, ImagePlacement.KittyKind.FIXED);
        KittyDrawList list = KittyDrawList.build(
            new GraphicsFrame(1L, 1L, -1L, new ImagePlacement[]{p}), 5, 5, 10, 10);
        KittyDrawList.Entry entry = list.getEntries().get(0);
        assertEquals(13, entry.getDestLeft());
        assertEquals(27, entry.getDestTop());
        assertEquals(10, entry.getDestWidth());
        assertEquals(10, entry.getDestHeight());
        assertEquals(1, entry.getLayer());
        assertEquals(0, entry.getZ());
    }

    public void testSkipsMalformedStaleAndUnsupportedPlacements() {
        ImagePlacement valid = placement(1, 0, 0, 0, 0, 10, 10, 0, 0, 10, 10);
        ImagePlacement unsupportedProtocol =
            raw(2, 1, 42, 0, 0, 0, 0, 1, 1, 0, 0, 10, 10, 0, 0, 10, 10);
        ImagePlacement stale = raw(3, ImagePlacement.PROTOCOL_KITTY, 0, 0, 0, 0, 0,
            1, 1, 0, 0, 10, 10, 0, 0, 10, 10);
        GraphicsFrame frame = new GraphicsFrame(1L, 1L, -1L, new ImagePlacement[]{
            valid,
            unsupportedProtocol,
            placement(4, -1, 0, 0, 0, 10, 10, 0, 0, 10, 10),
            placement(5, 3, 0, 0, 0, 10, 10, 0, 0, 10, 10),
            stale,
            raw(6, 0, 42, 0, 0, 0, 0, 0, 1, 0, 0, 10, 10, 0, 0, 10, 10),
            raw(7, 0, 42, 0, 0, 0, 0, 1, 0, 0, 0, 10, 10, 0, 0, 10, 10),
            placement(8, 0, 0, 0, 0, 0, 10, 0, 0, 10, 10),
            placement(9, 0, 0, 0, 0, 10, 0, 0, 0, 10, 10),
            placement(10, 0, 0, 0, 0, 10, 10, 0, 0, 0, 10),
            placement(11, 0, 0, 0, 0, 10, 10, 0, 0, 10, 0),
            placement(12, 0, 0, 0, 0, 10, 10, 4096, 0, 1, 1),
            placement(13, 0, 0, 0, 0, 10, 10, 0, 4096, 1, 1),
            placement(14, 0, 0, -100, 0, 10, 10, 0, 0, 10, 10),
            placement(15, 0, 0, Integer.MAX_VALUE, 0, 10, 10, 0, 0, 10, 10),
            placement(16, 0, 0, 0, Integer.MAX_VALUE, 10, 10, 0, 0, 10, 10)
        });

        KittyDrawList list = KittyDrawList.build(frame, 10, 10, 10, 10);
        assertEquals(1, list.size());
        assertSame(valid, list.getEntries().get(0).getPlacement());
    }

    public void testExtremeCoordinatesClipWithoutOverflow() {
        ImagePlacement p = placement(1, 0, 0, Integer.MIN_VALUE, 0,
            ImagePlacement.MAX_UINT32, 1, 0, 0, 4096, 1);
        GraphicsFrame frame = new GraphicsFrame(1L, 1L, -1L, new ImagePlacement[]{p});
        KittyDrawList list = KittyDrawList.build(frame, 10, 1, 1, 1);
        assertEquals(1, list.size());
        KittyDrawList.Entry entry = list.getEntries().get(0);
        assertEquals(0, entry.getDestLeft());
        assertEquals(0, entry.getDestTop());
        assertEquals(10, entry.getDestWidth());
        assertEquals(1, entry.getDestHeight());
        assertEquals(2048, entry.getSourceLeft());
        assertEquals(0, entry.getSourceTop());
        assertEquals(1, entry.getSourceWidth());
        assertEquals(1, entry.getSourceHeight());
    }

    public void testBuildValidationAndEmptyViewport() {
        GraphicsFrame empty = new GraphicsFrame(0L, 0L, -1L, new ImagePlacement[0]);
        assertTrue(KittyDrawList.build(empty, 10, 10, 10, 10).isEmpty());
        assertTrue(KittyDrawList.build(empty, 0, 10, 10, 10).isEmpty());
        assertTrue(KittyDrawList.build(empty, 10, 0, 10, 10).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> KittyDrawList.build(null, 10, 10, 10, 10));
        assertThrows(IllegalArgumentException.class, () -> KittyDrawList.build(empty, 10, 10, 0, 10));
        assertThrows(IllegalArgumentException.class, () -> KittyDrawList.build(empty, 10, 10, 10, -1));
        assertThrows(IllegalArgumentException.class, () -> KittyDrawList.build(empty, -1, 10, 10, 10));
        assertThrows(IllegalArgumentException.class, () -> KittyDrawList.build(empty, 10, -1, 10, 10));
        assertThrows(IllegalArgumentException.class,
            () -> KittyDrawList.build(empty, 2, 1, Integer.MAX_VALUE, 1));
        assertThrows(IllegalArgumentException.class,
            () -> KittyDrawList.build(empty, 1, 2, 1, Integer.MAX_VALUE));
    }
}
