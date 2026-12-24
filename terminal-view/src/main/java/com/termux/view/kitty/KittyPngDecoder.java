package com.termux.view.kitty;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import com.termux.terminal.graphics.ImageFormat;
import com.termux.terminal.graphics.ImagePixels;

/** Bounded Android BitmapFactory decoder for Kitty PNG images. */
public final class KittyPngDecoder {
    private KittyPngDecoder() {}

    /**
     * Decodes a PNG into unpremultiplied RGBA pixels, or returns null when the input is
     * malformed, exceeds the host limits, or the platform decoder fails.
     */
    public static ImagePixels decode(byte[] pngBytes) {
        try {
            KittyPngParser.Header header = KittyPngParser.parse(pngBytes);
            int width = header.getWidth();
            int height = header.getHeight();
            long pixelCount = (long) width * height;
            if (pixelCount > ImagePixels.MAX_PIXEL_COUNT
                || pixelCount * 4L > ImagePixels.MAX_DATA_BYTES) {
                return null;
            }

            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.length, bounds);
            if (bounds.outWidth != width || bounds.outHeight != height) return null;

            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inPreferredConfig = Bitmap.Config.ARGB_8888;
            options.inPremultiplied = false;
            options.inScaled = false;

            Bitmap bitmap = null;
            try {
                bitmap = BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.length, options);
                if (bitmap == null) return null;
                if (bitmap.getWidth() != width || bitmap.getHeight() != height) return null;
                if (bitmap.getConfig() != Bitmap.Config.ARGB_8888) return null;
                if (bitmap.getByteCount() > ImagePixels.MAX_DATA_BYTES) return null;

                int[] argb = new int[(int) pixelCount];
                bitmap.getPixels(argb, 0, width, 0, 0, width, height);
                byte[] rgba = argbToRgba(argb);
                return new ImagePixels(width, height, ImageFormat.RGBA, rgba);
            } finally {
                if (bitmap != null) bitmap.recycle();
            }
        } catch (Exception | OutOfMemoryError failure) {
            return null;
        }
    }

    /** Converts unpremultiplied ARGB_8888 pixels to unpremultiplied RGBA bytes. */
    static byte[] argbToRgba(int[] argb) {
        if (argb == null || argb.length > ImagePixels.MAX_PIXEL_COUNT)
            throw new IllegalArgumentException("Invalid ARGB pixel count");
        byte[] rgba = new byte[argb.length * 4];
        for (int i = 0, j = 0; i < argb.length; i++, j += 4) {
            int pixel = argb[i];
            rgba[j] = (byte) (pixel >>> 16);
            rgba[j + 1] = (byte) (pixel >>> 8);
            rgba[j + 2] = (byte) pixel;
            rgba[j + 3] = (byte) (pixel >>> 24);
        }
        return rgba;
    }
}
