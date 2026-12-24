package com.termux.view.kitty;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

public class KittyPngDecoderTest {
    @Test
    public void convertsArgbToUnpremultipliedRgba() {
        byte[] rgba = KittyPngDecoder.argbToRgba(new int[]{
            0x80FF8000,
            0x00010203,
            0xFFFFFFFF,
            0x00112233
        });
        assertArrayEquals(new byte[]{
            (byte) 0xFF, (byte) 0x80, 0x00, (byte) 0x80,
            0x01, 0x02, 0x03, 0x00,
            (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF,
            0x11, 0x22, 0x33, 0x00
        }, rgba);
    }

    @Test
    public void rejectsNullPixelArray() {
        assertThrows(IllegalArgumentException.class, () -> KittyPngDecoder.argbToRgba(null));
    }

    @Test
    public void returnsNullForInvalidPngInput() {
        assertNull(KittyPngDecoder.decode(null));
        assertNull(KittyPngDecoder.decode(new byte[0]));
        assertNull(KittyPngDecoder.decode(new byte[]{1, 2, 3, 4, 5, 6, 7, 8}));
    }
}
