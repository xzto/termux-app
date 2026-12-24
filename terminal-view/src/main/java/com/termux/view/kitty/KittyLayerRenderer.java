package com.termux.view.kitty;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;

import com.termux.terminal.graphics.ImagePlacement;
import com.termux.terminal.graphics.ImageSource;
import com.termux.terminal.graphics.KittyDrawList;

/** Draws one Kitty graphics layer onto a Canvas. */
public final class KittyLayerRenderer {
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect sourceRect = new Rect();
    private final Rect destRect = new Rect();

    /**
     * Draws entries for one layer in KittyDrawList order, loading missing bitmaps through cache.
     * Not thread-safe: call from the render thread that owns the Canvas.
     *
     * @return number of bitmaps drawn
     */
    public int drawLayer(Canvas canvas, KittyDrawList drawList, int layer,
                         KittyImageCache cache, ImageSource source) {
        if (canvas == null || drawList == null || cache == null)
            throw new IllegalArgumentException("Invalid layer draw arguments");
        if (layer < ImagePlacement.LAYER_BELOW_BACKGROUND
            || layer > ImagePlacement.LAYER_ABOVE_TEXT)
            throw new IllegalArgumentException("Invalid layer");
        int drawn = 0;
        for (KittyDrawList.Entry entry : drawList.getEntries()) {
            if (entry.getLayer() != layer) continue;
            Bitmap bitmap = cache.getOrLoad(entry.getPlacement(), source);
            if (bitmap == null || bitmap.isRecycled()) continue;
            if (!fitsBitmap(entry, bitmap.getWidth(), bitmap.getHeight())) continue;
            sourceRect.set(entry.getSourceLeft(), entry.getSourceTop(),
                entry.getSourceLeft() + entry.getSourceWidth(),
                entry.getSourceTop() + entry.getSourceHeight());
            destRect.set(entry.getDestLeft(), entry.getDestTop(),
                entry.getDestLeft() + entry.getDestWidth(),
                entry.getDestTop() + entry.getDestHeight());
            canvas.drawBitmap(bitmap, sourceRect, destRect, paint);
            drawn++;
        }
        return drawn;
    }

    /** Rejects rects that would overflow or fall outside the bitmap before reaching Canvas. */
    static boolean fitsBitmap(KittyDrawList.Entry entry, int bitmapWidth, int bitmapHeight) {
        if (entry == null || bitmapWidth <= 0 || bitmapHeight <= 0) return false;
        int sourceLeft = entry.getSourceLeft();
        int sourceTop = entry.getSourceTop();
        int sourceWidth = entry.getSourceWidth();
        int sourceHeight = entry.getSourceHeight();
        if (sourceLeft < 0 || sourceTop < 0 || sourceWidth <= 0 || sourceHeight <= 0) return false;
        if ((long) sourceLeft + sourceWidth > bitmapWidth
            || (long) sourceTop + sourceHeight > bitmapHeight)
            return false;
        int destLeft = entry.getDestLeft();
        int destTop = entry.getDestTop();
        int destWidth = entry.getDestWidth();
        int destHeight = entry.getDestHeight();
        if (destLeft < 0 || destTop < 0 || destWidth <= 0 || destHeight <= 0) return false;
        return (long) destLeft + destWidth <= Integer.MAX_VALUE
            && (long) destTop + destHeight <= Integer.MAX_VALUE;
    }
}
