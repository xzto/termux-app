package com.termux.view.kitty;

import android.graphics.Bitmap;

import com.termux.terminal.graphics.GraphicsFrame;
import com.termux.terminal.graphics.ImagePlacement;
import com.termux.terminal.graphics.ImageSource;

/** Android ARGB_8888 bitmap cache for Kitty graphics, bounded by an LRU byte budget. */
public final class KittyImageCache {
    public static final int DEFAULT_MAX_BYTES = KittyBitmapCache.DEFAULT_MAX_BYTES;

    private final KittyBitmapCache<Bitmap> cache;

    public KittyImageCache() {
        this(DEFAULT_MAX_BYTES);
    }

    public KittyImageCache(int maxBytes) {
        cache = new KittyBitmapCache<>(maxBytes, ANDROID_BITMAP_OPS);
    }

    public Bitmap getOrLoad(ImagePlacement placement, ImageSource source) {
        return cache.getOrLoad(placement, source);
    }

    /** Drops cached bitmaps not referenced by frame unless the cache is closed. */
    public void prune(GraphicsFrame frame) {
        cache.prune(frame);
    }

    /** Retains cached bitmaps for the last displayed frame and stops future fetches. */
    public void close() {
        cache.close();
    }

    /** Releases all cached bitmaps; intended for view or session teardown. */
    public void clear() {
        cache.clear();
    }

    public int size() { return cache.size(); }

    public long getByteSize() { return cache.getByteSize(); }

    public int getMaxBytes() { return cache.getMaxBytes(); }

    public boolean isClosed() { return cache.isClosed(); }

    // Bitmap.createBitmap(int[], ...) reads unpremultiplied colors and premultiplies them.
    // KittyPixelConverter already premultiplied, so undo it to avoid darkening alpha pixels.
    static void unpremultiplyForCreateBitmap(int[] premultipliedArgb) {
        for (int i = 0; i < premultipliedArgb.length; i++) {
            int pixel = premultipliedArgb[i];
            int alpha = pixel >>> 24;
            if (alpha == 0 || alpha == 255) continue;
            int r = (((pixel >>> 16) & 0xff) * 255 + alpha / 2) / alpha;
            int g = (((pixel >>> 8) & 0xff) * 255 + alpha / 2) / alpha;
            int b = ((pixel & 0xff) * 255 + alpha / 2) / alpha;
            premultipliedArgb[i] = alpha << 24 | r << 16 | g << 8 | b;
        }
    }

    private static final KittyBitmapCache.BitmapOps<Bitmap> ANDROID_BITMAP_OPS =
        new KittyBitmapCache.BitmapOps<Bitmap>() {
            @Override
            public Bitmap create(int width, int height, int[] premultipliedArgb) {
                unpremultiplyForCreateBitmap(premultipliedArgb);
                return Bitmap.createBitmap(premultipliedArgb, width, height,
                    Bitmap.Config.ARGB_8888);
            }

            @Override
            public int width(Bitmap bitmap) {
                return bitmap.getWidth();
            }

            @Override
            public int height(Bitmap bitmap) {
                return bitmap.getHeight();
            }

            @Override
            public void recycle(Bitmap bitmap) {
                if (!bitmap.isRecycled()) bitmap.recycle();
            }
        };
}
