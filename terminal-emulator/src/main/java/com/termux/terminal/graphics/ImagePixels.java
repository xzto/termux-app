package com.termux.terminal.graphics;

/** Immutable, validated copy of one image's raw pixels. */
public final class ImagePixels {
    public static final int MAX_DIMENSION = 4096;
    public static final int MAX_PIXEL_COUNT = 2_097_152;
    public static final int MAX_DATA_BYTES = 8 * 1024 * 1024;

    private final int width;
    private final int height;
    private final ImageFormat format;
    private final byte[] data;

    public ImagePixels(int width, int height, ImageFormat format, byte[] rawBytes) {
        if (format == null) throw new IllegalArgumentException("Invalid image format");
        if (width <= 0 || width > MAX_DIMENSION || height <= 0 || height > MAX_DIMENSION)
            throw new IllegalArgumentException("Invalid image dimensions");
        long pixelCount = (long) width * height;
        if (pixelCount > MAX_PIXEL_COUNT) throw new IllegalArgumentException("Image exceeds pixel limit");
        long expectedBytes = pixelCount * format.getBytesPerPixel();
        if (expectedBytes > MAX_DATA_BYTES) throw new IllegalArgumentException("Image exceeds byte limit");
        if (rawBytes == null || rawBytes.length != expectedBytes)
            throw new IllegalArgumentException("Invalid image data length");
        this.width = width;
        this.height = height;
        this.format = format;
        this.data = rawBytes.clone();
    }

    public int getWidth() {
        return width;
    }

    public int getHeight() {
        return height;
    }

    public ImageFormat getFormat() {
        return format;
    }

    public byte[] getBytes() {
        return data.clone();
    }

    // Package-private read access for KittyPixelConverter without copying the whole payload.
    byte[] rawBytes() {
        return data;
    }
}
