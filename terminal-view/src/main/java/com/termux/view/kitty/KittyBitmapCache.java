package com.termux.view.kitty;

import com.termux.terminal.graphics.GraphicsFrame;
import com.termux.terminal.graphics.ImagePixels;
import com.termux.terminal.graphics.ImagePlacement;
import com.termux.terminal.graphics.ImageSource;
import com.termux.terminal.graphics.KittyPixelConverter;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Generation-keyed LRU cache of converted Kitty bitmaps. Contains no Android types so budget,
 * eviction, key and retention behavior can be tested on the JVM.
 */
final class KittyBitmapCache<B> {
    static final int DEFAULT_MAX_BYTES = 16 * 1024 * 1024;

    interface BitmapOps<B> {
        B create(int width, int height, int[] premultipliedArgb);

        int width(B bitmap);

        int height(B bitmap);

        void recycle(B bitmap);
    }

    private static final class Entry<B> {
        final B bitmap;
        final long bytes;

        Entry(B bitmap, long bytes) {
            this.bitmap = bitmap;
            this.bytes = bytes;
        }
    }

    private final int maxBytes;
    private final BitmapOps<B> ops;
    private final LinkedHashMap<KittyCacheKey, Entry<B>> entries =
        new LinkedHashMap<>(16, 0.75f, true);
    private long byteSize;
    private boolean closed;

    KittyBitmapCache(int maxBytes, BitmapOps<B> ops) {
        if (maxBytes <= 0) throw new IllegalArgumentException("Invalid cache budget");
        if (ops == null) throw new IllegalArgumentException("Invalid bitmap ops");
        this.maxBytes = maxBytes;
        this.ops = ops;
    }

    B getOrLoad(ImagePlacement placement, ImageSource source) {
        if (placement == null) throw new IllegalArgumentException("Invalid placement");
        if (placement.getProtocol() != ImagePlacement.PROTOCOL_KITTY) return null;
        if (placement.getImageGeneration() == 0) return null;
        KittyCacheKey key = KittyCacheKey.from(placement);
        Entry<B> cached = entries.get(key);
        if (cached != null) return cached.bitmap;
        if (closed || source == null) return null;

        long sourceRight = placement.getSourceX() + placement.getSourceWidth();
        long sourceBottom = placement.getSourceY() + placement.getSourceHeight();
        if (sourceRight > ImagePixels.MAX_DIMENSION || sourceBottom > ImagePixels.MAX_DIMENSION)
            return null;

        int fetchLimit = Math.min(ImagePixels.MAX_DATA_BYTES, maxBytes);
        ImagePixels pixels;
        try {
            pixels = source.fetchImage(placement.getProtocol(), placement.getImageId(),
                placement.getImageGeneration(), fetchLimit);
        } catch (OutOfMemoryError e) {
            return null;
        }
        if (pixels == null) return null;
        if (pixels.getWidth() < sourceRight || pixels.getHeight() < sourceBottom) return null;

        long outputBytes = (long) pixels.getWidth() * pixels.getHeight() * 4L;
        if (outputBytes > maxBytes) return null;
        int[] argb;
        try {
            argb = KittyPixelConverter.convert(pixels, maxBytes);
        } catch (IllegalArgumentException | OutOfMemoryError e) {
            return null;
        }
        B bitmap;
        try {
            bitmap = ops.create(pixels.getWidth(), pixels.getHeight(), argb);
        } catch (RuntimeException | OutOfMemoryError e) {
            return null;
        }
        if (bitmap == null) return null;
        if (ops.width(bitmap) != pixels.getWidth() || ops.height(bitmap) != pixels.getHeight()) {
            ops.recycle(bitmap);
            return null;
        }
        put(key, bitmap, outputBytes);
        return bitmap;
    }

    /** Removes cached bitmaps not referenced by frame; a closed cache retains its snapshot. */
    void prune(GraphicsFrame frame) {
        if (frame == null) throw new IllegalArgumentException("Invalid frame");
        if (closed) return;
        Set<KittyCacheKey> referenced = new HashSet<>();
        for (ImagePlacement placement : frame.getPlacements()) {
            if (placement.getProtocol() != ImagePlacement.PROTOCOL_KITTY) continue;
            if (placement.getImageGeneration() == 0) continue;
            referenced.add(KittyCacheKey.from(placement));
        }
        List<B> removed = new ArrayList<>();
        Iterator<Map.Entry<KittyCacheKey, Entry<B>>> iterator = entries.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<KittyCacheKey, Entry<B>> mapEntry = iterator.next();
            if (referenced.contains(mapEntry.getKey())) continue;
            Entry<B> entry = mapEntry.getValue();
            iterator.remove();
            byteSize -= entry.bytes;
            removed.add(entry.bitmap);
        }
        recycleAll(removed);
    }

    /**
     * Stops fetching new generations while keeping cached bitmaps for the last displayed frame.
     * Call {@link #clear()} when the view or session is torn down.
     */
    void close() {
        closed = true;
    }

    void clear() {
        List<B> removed = new ArrayList<>(entries.size());
        for (Entry<B> entry : entries.values()) removed.add(entry.bitmap);
        entries.clear();
        byteSize = 0;
        recycleAll(removed);
    }

    int size() { return entries.size(); }

    long getByteSize() { return byteSize; }

    int getMaxBytes() { return maxBytes; }

    boolean isClosed() { return closed; }

    private void put(KittyCacheKey key, B bitmap, long bytes) {
        Entry<B> previous = entries.remove(key);
        if (previous != null) {
            byteSize -= previous.bytes;
            ops.recycle(previous.bitmap);
        }
        entries.put(key, new Entry<>(bitmap, bytes));
        byteSize += bytes;
        List<B> removed = new ArrayList<>();
        Iterator<Map.Entry<KittyCacheKey, Entry<B>>> iterator = entries.entrySet().iterator();
        while (byteSize > maxBytes && iterator.hasNext()) {
            Entry<B> entry = iterator.next().getValue();
            iterator.remove();
            byteSize -= entry.bytes;
            removed.add(entry.bitmap);
        }
        recycleAll(removed);
    }

    private void recycleAll(List<B> bitmaps) {
        for (B bitmap : bitmaps) ops.recycle(bitmap);
    }
}
