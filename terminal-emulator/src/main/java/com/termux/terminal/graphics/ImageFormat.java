package com.termux.terminal.graphics;

/** Raw pixel formats stored by the Kitty graphics layer, matching GhosttyKittyImageFormat values. */
public enum ImageFormat {
    RGB(0, 3),
    RGBA(1, 4),
    GRAY_ALPHA(3, 2),
    GRAY(4, 1);

    private final int nativeValue;
    private final int bytesPerPixel;

    ImageFormat(int nativeValue, int bytesPerPixel) {
        this.nativeValue = nativeValue;
        this.bytesPerPixel = bytesPerPixel;
    }

    public int getNativeValue() {
        return nativeValue;
    }

    public int getBytesPerPixel() {
        return bytesPerPixel;
    }

    /** Returns null for PNG and unknown values; stored pixels are always decoded raw formats. */
    public static ImageFormat fromNativeValue(int value) {
        for (ImageFormat format : values()) {
            if (format.nativeValue == value) return format;
        }
        return null;
    }
}
