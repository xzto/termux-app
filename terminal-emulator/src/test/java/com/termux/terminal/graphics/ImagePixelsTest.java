package com.termux.terminal.graphics;

import junit.framework.TestCase;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertThrows;

public class ImagePixelsTest extends TestCase {
    public void testCopiesBytes() {
        byte[] raw = {1, 2, 3};
        ImagePixels pixels = new ImagePixels(1, 1, ImageFormat.RGB, raw);
        raw[0] = 9;
        assertEquals(1, pixels.getWidth());
        assertEquals(1, pixels.getHeight());
        assertEquals(ImageFormat.RGB, pixels.getFormat());
        assertArrayEquals(new byte[]{1, 2, 3}, pixels.getBytes());

        byte[] copy = pixels.getBytes();
        copy[1] = 8;
        assertArrayEquals(new byte[]{1, 2, 3}, pixels.getBytes());
    }

    public void testFormatSizesAndNativeMapping() {
        assertEquals(3, ImageFormat.RGB.getBytesPerPixel());
        assertEquals(4, ImageFormat.RGBA.getBytesPerPixel());
        assertEquals(2, ImageFormat.GRAY_ALPHA.getBytesPerPixel());
        assertEquals(1, ImageFormat.GRAY.getBytesPerPixel());
        assertSame(ImageFormat.RGB, ImageFormat.fromNativeValue(0));
        assertSame(ImageFormat.RGBA, ImageFormat.fromNativeValue(1));
        assertSame(ImageFormat.GRAY_ALPHA, ImageFormat.fromNativeValue(3));
        assertSame(ImageFormat.GRAY, ImageFormat.fromNativeValue(4));
        assertNull(ImageFormat.fromNativeValue(2));
        assertNull(ImageFormat.fromNativeValue(-1));
        assertNull(ImageFormat.fromNativeValue(5));
    }

    public void testAcceptsAllFormatsAndPixelLimit() {
        assertEquals(1, new ImagePixels(1, 1, ImageFormat.RGB, new byte[3]).getWidth());
        assertEquals(1, new ImagePixels(1, 1, ImageFormat.RGBA, new byte[4]).getWidth());
        assertEquals(1, new ImagePixels(1, 1, ImageFormat.GRAY_ALPHA, new byte[2]).getWidth());
        assertEquals(1, new ImagePixels(1, 1, ImageFormat.GRAY, new byte[1]).getWidth());
        ImagePixels atLimit = new ImagePixels(4096, 512, ImageFormat.GRAY,
            new byte[ImagePixels.MAX_PIXEL_COUNT]);
        assertEquals(4096, atLimit.getWidth());
        assertEquals(512, atLimit.getHeight());
    }

    public void testRejectsMalformedPixels() {
        assertInvalid(1, 1, null, new byte[1]);
        assertInvalid(0, 1, ImageFormat.RGB, new byte[0]);
        assertInvalid(-1, 1, ImageFormat.RGB, new byte[0]);
        assertInvalid(1, 0, ImageFormat.RGB, new byte[0]);
        assertInvalid(ImagePixels.MAX_DIMENSION + 1, 1, ImageFormat.RGB, new byte[0]);
        assertInvalid(1, ImagePixels.MAX_DIMENSION + 1, ImageFormat.RGB, new byte[0]);
        assertInvalid(Integer.MAX_VALUE, Integer.MAX_VALUE, ImageFormat.RGBA, new byte[0]);
        assertInvalid(4096, 513, ImageFormat.RGBA, new byte[0]);
        assertInvalid(2, 2, ImageFormat.RGB, new byte[11]);
        assertInvalid(2, 2, ImageFormat.RGB, new byte[13]);
        assertInvalid(1, 1, ImageFormat.RGBA, null);
    }

    private static void assertInvalid(int width, int height, ImageFormat format, byte[] data) {
        assertThrows(IllegalArgumentException.class,
            () -> new ImagePixels(width, height, format, data));
    }
}
