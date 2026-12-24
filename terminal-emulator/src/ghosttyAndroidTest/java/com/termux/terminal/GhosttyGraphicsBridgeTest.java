package com.termux.terminal;

import com.termux.terminal.graphics.GraphicsFrame;
import com.termux.terminal.graphics.ImageFormat;
import com.termux.terminal.graphics.ImagePixels;
import com.termux.terminal.graphics.ImagePlacement;
import com.termux.terminal.graphics.ImageSource;

import java.nio.charset.StandardCharsets;

import junit.framework.TestCase;

public class GhosttyGraphicsBridgeTest extends TestCase {
    private static final String RGB_2X2 =
        "\033_Ga=T,f=24,i=1,s=2,v=2,c=2,r=1,p=7,z=5,q=2;/wAAAP8AAAD/////\033\\";

    private static void feed(GhosttyVt vt, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        vt.feed(bytes, 0, bytes.length);
    }

    private static void feed(SessionBackend backend, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        backend.feed(bytes, bytes.length);
    }

    private static ImagePlacement find(ImagePlacement[] placements, long imageId, long placementId) {
        for (ImagePlacement placement : placements) {
            if (placement.getImageId() == imageId && placement.getKittyPlacementId() == placementId)
                return placement;
        }
        fail("Missing placement image=" + imageId + " placement=" + placementId);
        return null;
    }

    public void testFrameCopyAndPixelGenerationChecks() {
        try (GhosttyVt vt = new GhosttyVt(20, 10, 8, 16)) {
            feed(vt, RGB_2X2);
            GraphicsFrame frame = vt.prepareGraphics(0);
            assertEquals(1, frame.getPlacementCount());
            assertTrue(frame.getPlacementsGeneration() != 0);
            assertTrue(frame.getStorageGeneration() != 0);
            assertEquals(-1L, frame.getNextAnimationMs());

            ImagePlacement p = frame.getPlacements()[0];
            assertEquals(ImagePlacement.PROTOCOL_KITTY, p.getProtocol());
            assertEquals(1, p.getImageId());
            assertEquals(7, p.getKittyPlacementId());
            assertEquals(ImagePlacement.KittyKind.FIXED, p.getKittyKind());
            assertEquals(ImagePlacement.LAYER_ABOVE_TEXT, p.getLayer());
            assertEquals(5, p.getZ());
            assertEquals(0, p.getViewportCol());
            assertEquals(0, p.getViewportRow());
            assertEquals(2, p.getGridCols());
            assertEquals(1, p.getGridRows());
            assertEquals(16, p.getPixelWidth());
            assertEquals(16, p.getPixelHeight());
            assertEquals(2, p.getSourceWidth());
            assertEquals(2, p.getSourceHeight());
            long generation = p.getImageGeneration();
            assertTrue(generation != 0);

            ImagePixels pixels = vt.fetchImage(ImagePlacement.PROTOCOL_KITTY, 1, generation, 0);
            assertNotNull(pixels);
            assertEquals(2, pixels.getWidth());
            assertEquals(2, pixels.getHeight());
            assertEquals(ImageFormat.RGB, pixels.getFormat());
            byte[] expected = {
                (byte) 255, 0, 0, 0, (byte) 255, 0,
                0, 0, (byte) 255, (byte) 255, (byte) 255, (byte) 255
            };
            byte[] actual = pixels.getBytes();
            assertEquals(expected.length, actual.length);
            for (int i = 0; i < expected.length; i++) assertEquals(expected[i], actual[i]);

            assertNotNull(vt.fetchImage(ImagePlacement.PROTOCOL_KITTY, 1, generation, expected.length));
            assertNull(vt.fetchImage(ImagePlacement.PROTOCOL_KITTY, 1, generation, expected.length - 1));
            assertNull(vt.fetchImage(ImagePlacement.PROTOCOL_KITTY, 1, generation + 1, 0));
            assertNull(vt.fetchImage(ImagePlacement.PROTOCOL_KITTY, 2, generation, 0));
            assertNull(vt.fetchImage(ImagePlacement.PROTOCOL_KITTY + 1, 1, generation, 0));
            assertNull(vt.fetchImage(ImagePlacement.PROTOCOL_KITTY, 1, 0, 0));

            long placementsGeneration = frame.getPlacementsGeneration();
            GraphicsFrame unchanged = vt.prepareGraphics(0);
            assertEquals(placementsGeneration, unchanged.getPlacementsGeneration());

            feed(vt, "\033_Ga=d,d=A,q=2\033\\");
            GraphicsFrame deleted = vt.prepareGraphics(0);
            assertEquals(0, deleted.getPlacementCount());
            assertTrue(deleted.getPlacementsGeneration() != placementsGeneration);
            assertNull(vt.fetchImage(ImagePlacement.PROTOCOL_KITTY, 1, generation, 0));
        }
    }

    public void testPlaceholderKindsLayersAndAnimation() {
        try (GhosttyVt vt = new GhosttyVt(20, 10, 8, 16)) {
            feed(vt, "\033_Ga=T,f=32,i=1,s=1,v=1,p=7,c=1,r=1,q=2;/wAA/w==\033\\");
            feed(vt, "\033_Ga=t,f=32,i=2,s=1,v=1,q=2;AAD//w==\033\\");
            feed(vt, "\033_Ga=p,i=2,p=8,P=1,Q=7,c=1,r=1,q=2\033\\");
            feed(vt, "\033_Ga=p,i=2,p=9,P=2,Q=8,c=1,r=1,q=2\033\\");
            GraphicsFrame frame = vt.prepareGraphics(0);
            assertEquals(3, frame.getPlacementCount());
            ImagePlacement[] placements = frame.getPlacements();
            assertEquals(ImagePlacement.KittyKind.FIXED,
                find(placements, 1, 7).getKittyKind());
            assertEquals(ImagePlacement.KittyKind.RELATIVE,
                find(placements, 2, 8).getKittyKind());
            assertEquals(ImagePlacement.KittyKind.RELATIVE,
                find(placements, 2, 9).getKittyKind());

            feed(vt, "\033_Ga=T,U=1,f=32,i=3,s=1,v=1,c=2,r=1,q=2;AP8A/w==\033\\");
            feed(vt, "\r\n\033[38;5;3m\udbfb\udeee\u0305\u0305\udbfb\udeee\u0305\u030d\033[39m");
            feed(vt, "\033_Ga=T,f=32,i=4,s=1,v=1,z=-3,q=2;/wAA/w==\033\\");
            frame = vt.prepareGraphics(0);
            placements = frame.getPlacements();
            ImagePlacement virtual = find(placements, 3, 0);
            assertEquals(ImagePlacement.KittyKind.VIRTUAL, virtual.getKittyKind());
            assertEquals(ImagePlacement.LAYER_BELOW_TEXT, virtual.getLayer());
            assertEquals(1, virtual.getGridRows());
            ImagePlacement below = find(placements, 4, 0);
            assertEquals(ImagePlacement.LAYER_BELOW_TEXT, below.getLayer());
            assertEquals(-3, below.getZ());
        }

        try (GhosttyVt vt = new GhosttyVt(20, 10, 8, 16)) {
            feed(vt, "\033_Ga=T,f=32,i=3,s=1,v=1,q=2;/wAA/w==\033\\");
            feed(vt, "\033_Ga=f,f=32,i=3,s=1,v=1,z=40,q=2;AAD//w==\033\\");
            feed(vt, "\033_Ga=a,i=3,r=1,z=30,q=2\033\\");
            feed(vt, "\033_Ga=a,i=3,s=3,q=2\033\\");
            GraphicsFrame first = vt.prepareGraphics(0);
            assertEquals(1, first.getPlacementCount());
            assertEquals(30L, first.getNextAnimationMs());
            long firstGeneration = first.getPlacements()[0].getImageGeneration();

            GraphicsFrame ticked = vt.prepareGraphics(30);
            assertEquals(70L, ticked.getNextAnimationMs());
            long nextGeneration = ticked.getPlacements()[0].getImageGeneration();
            assertTrue(firstGeneration != nextGeneration);
            assertNull(vt.fetchImage(ImagePlacement.PROTOCOL_KITTY, 3, firstGeneration, 0));
            ImagePixels pixels = vt.fetchImage(ImagePlacement.PROTOCOL_KITTY, 3, nextGeneration, 0);
            assertNotNull(pixels);
            byte[] expected = {0, 0, (byte) 255, (byte) 255};
            byte[] actual = pixels.getBytes();
            assertEquals(expected.length, actual.length);
            for (int i = 0; i < expected.length; i++) assertEquals(expected[i], actual[i]);

            feed(vt, "\033_Ga=a,i=3,s=1,q=2\033\\");
            assertEquals(-1L, vt.prepareGraphics(70).getNextAnimationMs());
        }
    }

    public void testBackendOwnsFrameAndGenerationCheckedSource() {
        GhosttySessionBackend backend = (GhosttySessionBackend) GhosttySessionBackend.FACTORY
            .create(null, 20, 10, 8, 16, 100, null);
        TerminalGraphics graphics = backend.getGraphics();
        assertSame(backend, graphics);
        assertSame(backend.getGraphicsFrame(), graphics.getGraphicsFrame());
        ImageSource source = graphics.getImageSource();
        long replacementGeneration = 0;
        try {
            assertEquals(0, backend.getGraphicsFrame().getPlacementCount());
            feed(backend, RGB_2X2);
            GraphicsFrame frame = backend.getGraphicsFrame();
            assertEquals(1, frame.getPlacementCount());
            ImagePlacement p = frame.getPlacements()[0];
            assertNotNull(source.fetchImage(ImagePlacement.PROTOCOL_KITTY, 1,
                p.getImageGeneration(), 0));
            assertNull(source.fetchImage(ImagePlacement.PROTOCOL_KITTY, 1,
                p.getImageGeneration() + 1, 0));
            assertNull(source.fetchImage(ImagePlacement.PROTOCOL_KITTY + 1, 1,
                p.getImageGeneration(), 0));

            GraphicsFrame refreshed = backend.prepareGraphics(frame.getNextAnimationMs() < 0
                ? System.nanoTime() / 1_000_000L : frame.getNextAnimationMs());
            assertEquals(1, refreshed.getPlacementCount());
            long oldGeneration = p.getImageGeneration();
            feed(backend, "\033_Ga=T,f=32,i=1,s=1,v=1,c=1,r=1,q=2;AAD//w==\033\\");
            ImagePlacement replacement = backend.getGraphicsFrame().getPlacements()[0];
            replacementGeneration = replacement.getImageGeneration();
            assertTrue(replacementGeneration != oldGeneration);
            assertNull(source.fetchImage(ImagePlacement.PROTOCOL_KITTY, 1, oldGeneration, 0));
            assertNotNull(source.fetchImage(ImagePlacement.PROTOCOL_KITTY, 1,
                replacementGeneration, 0));
        } finally {
            backend.close();
        }
        assertEquals(1, backend.getGraphicsFrame().getPlacementCount());
        assertNull(backend.getImageSource().fetchImage(ImagePlacement.PROTOCOL_KITTY, 1,
            replacementGeneration, 0));
        assertSame(backend.getGraphicsFrame(), backend.prepareGraphics(0));
    }

    public void testBackendGraphicsPreparationIsMonotonicAndRetained() {
        GhosttySessionBackend backend = (GhosttySessionBackend) GhosttySessionBackend.FACTORY
            .create(null, 20, 10, 8, 16, 100, null);
        try {
            TerminalGraphics graphics = backend.getGraphics();
            feed(backend, "\033_Ga=T,f=32,i=1,s=1,v=1,q=2;/wAA/w==\033\\");
            feed(backend, "\033_Ga=f,f=32,i=1,s=1,v=1,z=40,q=2;AAD//w==\033\\");
            feed(backend, "\033_Ga=a,i=1,r=1,z=30,q=2\033\\");
            assertEquals(-1L, backend.getGraphicsFrame().getNextAnimationMs());
            feed(backend, "\033_Ga=a,i=1,s=3,q=2\033\\");
            long nextMs = backend.getGraphicsFrame().getNextAnimationMs();
            assertTrue(nextMs >= 0);
            GraphicsFrame clamped = graphics.prepareGraphics(0);
            assertEquals(1, clamped.getPlacementCount());
            assertTrue(clamped.getNextAnimationMs() >= nextMs);
        } finally {
            backend.close();
        }
        assertEquals(1, backend.getGraphics().getGraphicsFrame().getPlacementCount());
        assertSame(backend.getGraphicsFrame(), backend.prepareGraphics(0));
    }
}
