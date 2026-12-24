package com.termux.terminal.graphics;

import junit.framework.TestCase;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertThrows;

public class KittyPixelConverterTest extends TestCase {
    public void testConvertsRgbAndGray() {
        int[] rgb = KittyPixelConverter.convert(new ImagePixels(2, 1, ImageFormat.RGB,
            new byte[]{10, 20, 30, (byte) 255, (byte) 128, 0}));
        assertArrayEquals(new int[]{0xFF0A141E, 0xFFFF8000}, rgb);

        int[] gray = KittyPixelConverter.convert(new ImagePixels(3, 1, ImageFormat.GRAY,
            new byte[]{0, 127, (byte) 255}));
        assertArrayEquals(new int[]{0xFF000000, 0xFF7F7F7F, 0xFFFFFFFF}, gray);
    }

    public void testConvertsRgbaWithPremultiplication() {
        int[] argb = KittyPixelConverter.convert(new ImagePixels(4, 1, ImageFormat.RGBA, new byte[]{
            (byte) 255, (byte) 128, 0, (byte) 128,
            10, 20, 30, 0,
            (byte) 200, 100, 50, (byte) 255,
            (byte) 255, (byte) 255, (byte) 255, 1
        }));
        assertArrayEquals(new int[]{
            0x80804000,
            0x00000000,
            0xFFC86432,
            0x01010101
        }, argb);
    }

    public void testConvertsGrayAlphaWithPremultiplication() {
        int[] argb = KittyPixelConverter.convert(new ImagePixels(2, 1, ImageFormat.GRAY_ALPHA,
            new byte[]{(byte) 200, 100, (byte) 255, (byte) 128}));
        assertArrayEquals(new int[]{0x644E4E4E, 0x80808080}, argb);
    }

    public void testPremultipliedChannelsNeverExceedAlpha() {
        int[] samples = {0, 1, 127, 128, 254, 255};
        int count = 0;
        for (int a = 0; a < samples.length; a++) {
            for (int r = 0; r < samples.length; r++) {
                for (int g = 0; g < samples.length; g++) {
                    for (int b = 0; b < samples.length; b++) count++;
                }
            }
        }
        byte[] data = new byte[count * 4];
        int index = 0;
        for (int a : samples) {
            for (int r : samples) {
                for (int g : samples) {
                    for (int b : samples) {
                        data[index++] = (byte) r;
                        data[index++] = (byte) g;
                        data[index++] = (byte) b;
                        data[index++] = (byte) a;
                    }
                }
            }
        }
        int[] argb = KittyPixelConverter.convert(new ImagePixels(count, 1, ImageFormat.RGBA, data));
        for (int value : argb) {
            int alpha = value >>> 24;
            assertTrue(((value >>> 16) & 0xff) <= alpha);
            assertTrue(((value >>> 8) & 0xff) <= alpha);
            assertTrue((value & 0xff) <= alpha);
            if (alpha == 0) assertEquals(0, value);
        }
    }

    public void testEnforcesOutputBudget() {
        assertEquals(ImagePixels.MAX_PIXEL_COUNT * 4, KittyPixelConverter.MAX_OUTPUT_BYTES);
        ImagePixels onePixel = new ImagePixels(1, 1, ImageFormat.RGBA, new byte[4]);
        assertEquals(1, KittyPixelConverter.convert(onePixel, 4).length);
        assertThrows(IllegalArgumentException.class, () -> KittyPixelConverter.convert(onePixel, 3));
        assertThrows(IllegalArgumentException.class, () -> KittyPixelConverter.convert(onePixel, -1));
        assertThrows(IllegalArgumentException.class,
            () -> KittyPixelConverter.convert((ImagePixels) null));

        ImagePixels twoPixels = new ImagePixels(2, 1, ImageFormat.RGBA, new byte[8]);
        assertEquals(2, KittyPixelConverter.convert(twoPixels, 8).length);
        assertThrows(IllegalArgumentException.class, () -> KittyPixelConverter.convert(twoPixels, 7));
    }
}
