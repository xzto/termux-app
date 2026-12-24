package com.termux.terminal.graphics;

/** Converts decoded Kitty pixel formats into premultiplied ARGB_8888 pixels. */
public final class KittyPixelConverter {
    public static final int MAX_OUTPUT_BYTES = ImagePixels.MAX_PIXEL_COUNT * 4;

    private KittyPixelConverter() {}

    public static int[] convert(ImagePixels pixels) {
        return convert(pixels, MAX_OUTPUT_BYTES);
    }

    /** Rejects images whose ARGB output would exceed maxOutputBytes or the absolute output cap. */
    public static int[] convert(ImagePixels pixels, long maxOutputBytes) {
        if (pixels == null) throw new IllegalArgumentException("Invalid pixels");
        long pixelCount = (long) pixels.getWidth() * pixels.getHeight();
        long outputBytes = pixelCount * 4L;
        if (outputBytes > MAX_OUTPUT_BYTES || maxOutputBytes < outputBytes)
            throw new IllegalArgumentException("Image output exceeds budget");
        int count = (int) pixelCount;
        int[] argb = new int[count];
        byte[] data = pixels.rawBytes();
        switch (pixels.getFormat()) {
            case RGB:
                for (int i = 0, j = 0; i < count; i++, j += 3) {
                    argb[i] = 0xff000000 | (data[j] & 0xff) << 16
                        | (data[j + 1] & 0xff) << 8 | (data[j + 2] & 0xff);
                }
                break;
            case RGBA:
                for (int i = 0, j = 0; i < count; i++, j += 4) {
                    int alpha = data[j + 3] & 0xff;
                    argb[i] = alpha << 24
                        | premultiply(data[j] & 0xff, alpha) << 16
                        | premultiply(data[j + 1] & 0xff, alpha) << 8
                        | premultiply(data[j + 2] & 0xff, alpha);
                }
                break;
            case GRAY_ALPHA:
                for (int i = 0, j = 0; i < count; i++, j += 2) {
                    int alpha = data[j + 1] & 0xff;
                    int gray = premultiply(data[j] & 0xff, alpha);
                    argb[i] = alpha << 24 | gray << 16 | gray << 8 | gray;
                }
                break;
            case GRAY:
                for (int i = 0; i < count; i++) {
                    int gray = data[i] & 0xff;
                    argb[i] = 0xff000000 | gray << 16 | gray << 8 | gray;
                }
                break;
            default:
                throw new IllegalArgumentException("Unsupported image format");
        }
        return argb;
    }

    private static int premultiply(int channel, int alpha) {
        return (channel * alpha + 127) / 255;
    }
}
