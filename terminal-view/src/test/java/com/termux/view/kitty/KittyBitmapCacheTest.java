package com.termux.view.kitty;

import com.termux.terminal.graphics.GraphicsFrame;
import com.termux.terminal.graphics.ImageFormat;
import com.termux.terminal.graphics.ImagePixels;
import com.termux.terminal.graphics.ImagePlacement;
import com.termux.terminal.graphics.ImageSource;

import junit.framework.TestCase;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertThrows;

public class KittyBitmapCacheTest extends TestCase {
    private static final class FakeBitmap {
        final int width;
        final int height;
        final int[] argb;
        boolean recycled;

        FakeBitmap(int width, int height, int[] argb) {
            this.width = width;
            this.height = height;
            this.argb = argb;
        }
    }

    private static final class FakeOps implements KittyBitmapCache.BitmapOps<FakeBitmap> {
        int created;
        int recycled;
        int widthDelta;
        boolean throwOutOfMemory;

        @Override
        public FakeBitmap create(int width, int height, int[] premultipliedArgb) {
            created++;
            if (throwOutOfMemory) throw new OutOfMemoryError("create");
            return new FakeBitmap(width + widthDelta, height, premultipliedArgb);
        }

        @Override
        public int width(FakeBitmap bitmap) { return bitmap.width; }

        @Override
        public int height(FakeBitmap bitmap) { return bitmap.height; }

        @Override
        public void recycle(FakeBitmap bitmap) {
            bitmap.recycled = true;
            recycled++;
        }
    }

    private static final class FakeSource implements ImageSource {
        final Map<String, ImagePixels> images = new HashMap<>();
        int calls;
        int lastMaxBytes;
        boolean returnNull;
        boolean throwOutOfMemory;

        void put(long imageId, long generation, ImagePixels pixels) {
            images.put(imageId + ":" + generation, pixels);
        }

        @Override
        public ImagePixels fetchImage(int protocol, long imageId, long generation, int maxBytes) {
            calls++;
            lastMaxBytes = maxBytes;
            if (throwOutOfMemory) throw new OutOfMemoryError("fetch");
            if (returnNull) return null;
            return images.get(imageId + ":" + generation);
        }
    }

    private static ImagePlacement placement(long imageId, long generation, int layer, int col,
                                            long sourceWidth, long sourceHeight) {
        return new ImagePlacement(ImagePlacement.PROTOCOL_KITTY, imageId, generation, layer, 0,
            col, 0, 1, 1, 0, 0, sourceWidth, sourceHeight, 0, 0, sourceWidth, sourceHeight,
            0, ImagePlacement.KittyKind.FIXED);
    }

    private static ImagePixels gray(int width, int height, int value) {
        return new ImagePixels(width, height, ImageFormat.GRAY, new byte[width * height]);
    }

    private static ImagePixels rgba(int width, int height, byte[] data) {
        return new ImagePixels(width, height, ImageFormat.RGBA, data);
    }

    public void testReusesByImageIdAndGenerationAcrossPlacements() {
        FakeOps ops = new FakeOps();
        KittyBitmapCache<FakeBitmap> cache = new KittyBitmapCache<>(1024, ops);
        FakeSource source = new FakeSource();
        source.put(7, 11, gray(1, 1, 1));
        source.put(7, 12, gray(1, 1, 2));

        ImagePlacement first = placement(7, 11, ImagePlacement.LAYER_BELOW_TEXT, 0, 1, 1);
        ImagePlacement moved = placement(7, 11, ImagePlacement.LAYER_ABOVE_TEXT, 5, 1, 1);
        FakeBitmap bitmap = cache.getOrLoad(first, source);
        assertNotNull(bitmap);
        assertSame(bitmap, cache.getOrLoad(moved, source));
        assertEquals(1, source.calls);
        assertEquals(1, ops.created);
        assertEquals(4L, cache.getByteSize());

        FakeBitmap replaced = cache.getOrLoad(placement(7, 12, 0, 0, 1, 1), source);
        assertNotNull(replaced);
        assertNotSame(bitmap, replaced);
        assertEquals(2, source.calls);
        assertEquals(2, ops.created);
        assertSame(bitmap, cache.getOrLoad(first, source));
        assertEquals(2, source.calls);
        assertEquals(2, cache.size());
    }

    public void testConvertsRawPixelsThroughKittyPixelConverter() {
        FakeOps ops = new FakeOps();
        KittyBitmapCache<FakeBitmap> cache = new KittyBitmapCache<>(1024, ops);
        FakeSource source = new FakeSource();
        source.put(1, 5, rgba(1, 1, new byte[]{(byte) 255, (byte) 128, 0, (byte) 128}));
        FakeBitmap bitmap = cache.getOrLoad(
            placement(1, 5, 0, 0, 1, 1), source);
        assertNotNull(bitmap);
        assertArrayEquals(new int[]{0x80804000}, bitmap.argb);
        assertEquals(4L, cache.getByteSize());
    }

    public void testLruEvictsLeastRecentlyUsedWithinByteBudget() {
        FakeOps ops = new FakeOps();
        KittyBitmapCache<FakeBitmap> cache = new KittyBitmapCache<>(8, ops);
        FakeSource source = new FakeSource();
        source.put(1, 1, gray(1, 1, 1));
        source.put(2, 1, gray(1, 1, 1));
        source.put(3, 1, gray(1, 1, 1));

        ImagePlacement a = placement(1, 1, 0, 0, 1, 1);
        ImagePlacement b = placement(2, 1, 0, 0, 1, 1);
        ImagePlacement c = placement(3, 1, 0, 0, 1, 1);
        FakeBitmap bitmapA = cache.getOrLoad(a, source);
        FakeBitmap bitmapB = cache.getOrLoad(b, source);
        assertNotNull(bitmapA);
        assertNotNull(bitmapB);
        assertEquals(8L, cache.getByteSize());

        assertSame(bitmapA, cache.getOrLoad(a, source));
        FakeBitmap bitmapC = cache.getOrLoad(c, source);
        assertNotNull(bitmapC);
        assertEquals(2, cache.size());
        assertEquals(8L, cache.getByteSize());
        assertTrue(bitmapB.recycled);
        assertTrue(!bitmapA.recycled);
        assertTrue(!bitmapC.recycled);
        assertEquals(1, ops.recycled);
        assertSame(bitmapA, cache.getOrLoad(a, source));
    }

    public void testRejectsImageLargerThanBudgetBeforeConversion() {
        FakeOps ops = new FakeOps();
        KittyBitmapCache<FakeBitmap> cache = new KittyBitmapCache<>(8, ops);
        FakeSource source = new FakeSource();
        source.put(1, 1, gray(2, 2, 1));
        assertNull(cache.getOrLoad(placement(1, 1, 0, 0, 2, 2), source));
        assertEquals(1, source.calls);
        assertEquals(8, source.lastMaxBytes);
        assertEquals(0, ops.created);
        assertEquals(0, cache.size());
    }

    public void testPruneDropsStaleGenerationsAndUnreferencedKeys() {
        FakeOps ops = new FakeOps();
        KittyBitmapCache<FakeBitmap> cache = new KittyBitmapCache<>(1024, ops);
        FakeSource source = new FakeSource();
        source.put(1, 1, gray(1, 1, 1));
        source.put(1, 2, gray(1, 1, 1));
        source.put(2, 1, gray(1, 1, 1));
        FakeBitmap oldGeneration = cache.getOrLoad(placement(1, 1, 0, 0, 1, 1), source);
        FakeBitmap currentGeneration = cache.getOrLoad(placement(1, 2, 0, 0, 1, 1), source);
        FakeBitmap otherImage = cache.getOrLoad(placement(2, 1, 0, 0, 1, 1), source);
        assertEquals(3, cache.size());

        ImagePlacement current = placement(1, 2, 0, 0, 1, 1);
        cache.prune(new GraphicsFrame(2L, 2L, -1L, new ImagePlacement[]{current}));
        assertEquals(1, cache.size());
        assertSame(currentGeneration, cache.getOrLoad(current, source));
        assertTrue(oldGeneration.recycled);
        assertTrue(otherImage.recycled);
        assertTrue(!currentGeneration.recycled);
        assertEquals(3, source.calls);

        cache.prune(new GraphicsFrame(3L, 3L, -1L, new ImagePlacement[0]));
        assertEquals(0, cache.size());
        assertEquals(0L, cache.getByteSize());
        assertTrue(currentGeneration.recycled);
    }

    public void testPruneIgnoresStaleAndUnsupportedReferences() {
        FakeOps ops = new FakeOps();
        KittyBitmapCache<FakeBitmap> cache = new KittyBitmapCache<>(1024, ops);
        FakeSource source = new FakeSource();
        source.put(1, 1, gray(1, 1, 1));
        FakeBitmap bitmap = cache.getOrLoad(placement(1, 1, 0, 0, 1, 1), source);
        ImagePlacement stale = placement(1, 0, 0, 0, 1, 1);
        ImagePlacement unsupported = new ImagePlacement(1, 1, 1, 0, 0, 0, 0,
            1, 1, 0, 0, 1, 1, 0, 0, 1, 1, 0, ImagePlacement.KittyKind.FIXED);
        cache.prune(new GraphicsFrame(1L, 1L, -1L, new ImagePlacement[]{stale, unsupported}));
        assertEquals(0, cache.size());
        assertTrue(bitmap.recycled);
    }

    public void testCloseRetainsSnapshotAndStopsFutureFetches() {
        FakeOps ops = new FakeOps();
        KittyBitmapCache<FakeBitmap> cache = new KittyBitmapCache<>(1024, ops);
        FakeSource source = new FakeSource();
        source.put(1, 1, gray(1, 1, 1));
        source.put(2, 1, gray(1, 1, 1));
        ImagePlacement retained = placement(1, 1, 0, 0, 1, 1);
        FakeBitmap bitmap = cache.getOrLoad(retained, source);
        assertNotNull(bitmap);
        int calls = source.calls;

        cache.close();
        assertTrue(cache.isClosed());
        cache.prune(new GraphicsFrame(2L, 2L, -1L, new ImagePlacement[0]));
        assertEquals(1, cache.size());
        assertTrue(!bitmap.recycled);
        assertSame(bitmap, cache.getOrLoad(retained, source));
        assertNull(cache.getOrLoad(placement(2, 1, 0, 0, 1, 1), source));
        assertEquals(calls, source.calls);

        cache.clear();
        assertEquals(0, cache.size());
        assertTrue(bitmap.recycled);
        assertTrue(cache.isClosed());
    }

    public void testMalformedInputsAndSourceFailuresReturnNull() {
        FakeOps ops = new FakeOps();
        KittyBitmapCache<FakeBitmap> cache = new KittyBitmapCache<>(1024, ops);
        FakeSource source = new FakeSource();
        assertNull(cache.getOrLoad(placement(1, 0, 0, 0, 1, 1), source));
        ImagePlacement otherProtocol = new ImagePlacement(1, 1, 1, 0, 0, 0, 0,
            1, 1, 0, 0, 1, 1, 0, 0, 1, 1, 0, ImagePlacement.KittyKind.FIXED);
        assertNull(cache.getOrLoad(otherProtocol, source));
        assertEquals(0, source.calls);

        source.put(1, 1, gray(1, 1, 1));
        assertNull(cache.getOrLoad(placement(1, 1, 0, 0, 1, 1), null));
        source.returnNull = true;
        assertNull(cache.getOrLoad(placement(1, 1, 0, 0, 1, 1), source));
        source.returnNull = false;
        source.put(1, 2, gray(1, 1, 1));
        assertNull(cache.getOrLoad(placement(1, 2, 0, 0, 2, 1), source));
        source.put(1, 3, gray(1, 1, 1));
        assertNull(cache.getOrLoad(placement(1, 3, 0, 0, ImagePixels.MAX_DIMENSION + 1L, 1),
            source));
        assertEquals(2, source.calls);
        assertEquals(0, ops.created);
        assertEquals(0, cache.size());
    }

    public void testRejectsWrongBitmapDimensions() {
        FakeOps ops = new FakeOps();
        ops.widthDelta = 1;
        KittyBitmapCache<FakeBitmap> cache = new KittyBitmapCache<>(1024, ops);
        FakeSource source = new FakeSource();
        source.put(1, 1, gray(1, 1, 1));
        assertNull(cache.getOrLoad(placement(1, 1, 0, 0, 1, 1), source));
        assertEquals(1, ops.created);
        assertEquals(1, ops.recycled);
        assertEquals(0, cache.size());
    }

    public void testOutOfMemoryDuringFetchReturnsNullWithoutCaching() {
        FakeOps ops = new FakeOps();
        KittyBitmapCache<FakeBitmap> cache = new KittyBitmapCache<>(1024, ops);
        FakeSource source = new FakeSource();
        source.throwOutOfMemory = true;
        assertNull(cache.getOrLoad(placement(1, 1, 0, 0, 1, 1), source));
        assertEquals(1, source.calls);
        assertEquals(0, ops.created);
        assertEquals(0, cache.size());
        assertEquals(0L, cache.getByteSize());
    }

    public void testOutOfMemoryDuringBitmapCreateReturnsNullWithoutCaching() {
        FakeOps ops = new FakeOps();
        ops.throwOutOfMemory = true;
        KittyBitmapCache<FakeBitmap> cache = new KittyBitmapCache<>(1024, ops);
        FakeSource source = new FakeSource();
        source.put(1, 1, gray(1, 1, 1));
        assertNull(cache.getOrLoad(placement(1, 1, 0, 0, 1, 1), source));
        assertEquals(1, ops.created);
        assertEquals(0, cache.size());
        assertEquals(0L, cache.getByteSize());
    }

    public void testValidationAndConstructor() {
        FakeOps ops = new FakeOps();
        assertThrows(IllegalArgumentException.class, () -> new KittyBitmapCache<FakeBitmap>(0, ops));
        assertThrows(IllegalArgumentException.class,
            () -> new KittyBitmapCache<FakeBitmap>(-1, ops));
        assertThrows(IllegalArgumentException.class,
            () -> new KittyBitmapCache<FakeBitmap>(16, null));
        KittyBitmapCache<FakeBitmap> cache = new KittyBitmapCache<>(16, ops);
        assertEquals(16, cache.getMaxBytes());
        assertThrows(IllegalArgumentException.class, () -> cache.getOrLoad(null, null));
        assertThrows(IllegalArgumentException.class, () -> cache.prune(null));
    }
}
