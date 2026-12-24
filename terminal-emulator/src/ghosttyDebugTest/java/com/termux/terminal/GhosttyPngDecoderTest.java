package com.termux.terminal;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class GhosttyPngDecoderTest {
    private static final byte[] SIGNATURE = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};
    private static final byte[] REAL_PNG = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP4z8DwHwAFAAH/VscvDQAAAABJRU5ErkJggg==");

    @Test
    public void convertsArgbToUnpremultipliedRgba() {
        byte[] rgba = GhosttyPngDecoder.argbToRgba(new int[]{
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
    public void validatesHeaderAndLimits() {
        GhosttyPngDecoder.Header header = GhosttyPngDecoder.parseHeader(REAL_PNG);
        assertEquals(1, header.width);
        assertEquals(1, header.height);

        GhosttyPngDecoder.Header absolute = GhosttyPngDecoder.parseHeader(png(4096, 512, 8, 6));
        assertEquals(4096, absolute.width);
        assertEquals(512, absolute.height);
        assertThrows(IllegalArgumentException.class, () -> GhosttyPngDecoder.parseHeader(null));
        assertThrows(IllegalArgumentException.class, () -> GhosttyPngDecoder.parseHeader(new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> GhosttyPngDecoder.parseHeader(new byte[32]));
        assertThrows(IllegalArgumentException.class, () -> GhosttyPngDecoder.parseHeader(new byte[GhosttyPngDecoder.MAX_ENCODED_BYTES + 1]));
        assertThrows(IllegalArgumentException.class, () -> GhosttyPngDecoder.parseHeader(png(0, 1, 8, 6)));
        assertThrows(IllegalArgumentException.class, () -> GhosttyPngDecoder.parseHeader(png(4097, 1, 8, 6)));
        assertThrows(IllegalArgumentException.class, () -> GhosttyPngDecoder.parseHeader(png(4096, 513, 8, 6)));
        assertThrows(IllegalArgumentException.class, () -> GhosttyPngDecoder.parseHeader(png(1, 1, 8, 5)));
        assertThrows(IllegalArgumentException.class, () -> GhosttyPngDecoder.parseHeader(png(1, 1, 8, 6, 1, 0, 0)));
    }

    @Test
    public void parsesValidColorTypesAndInterlacedPng() {
        String[] rgbGrayPalette = {
            "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAFklEQVR42mMQVDJ2CU1jKO+YuWr3GQAZnwUvL6oO8QAAAABJRU5ErkJggg==",
            "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAAAAABX3VL4AAAADklEQVR42mNgqGdo+A8ABAEB/1dECrMAAAAASUVORK5CYII=",
            "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACAgMAAAAP2OW3AAAADFBMVEX/AAAA/wAAAP///wDWAo97AAAADElEQVR42mMQYNgAAADkAMEZVTv7AAAAAElFTkSuQmCC",
        };
        for (String encoded : rgbGrayPalette) {
            GhosttyPngDecoder.Header header = GhosttyPngDecoder.parseHeader(Base64.getDecoder().decode(encoded));
            assertEquals(2, header.width);
            assertEquals(2, header.height);
            assertEquals(0, header.interlace);
        }
        GhosttyPngDecoder.Header interlaced = GhosttyPngDecoder.parseHeader(Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAFoEvQfAAAADUlEQVR42mP4z8DwHwAFAAH/VscvDQAAAABJRU5ErkJggg=="));
        assertEquals(1, interlaced.width);
        assertEquals(1, interlaced.height);
        assertEquals(1, interlaced.interlace);
    }

    @Test
    public void rejectsBrokenChunkStructure() {
        byte[] badCrc = REAL_PNG.clone();
        badCrc[8 + 8 + 13 + 1] ^= 1;
        assertThrows(IllegalArgumentException.class, () -> GhosttyPngDecoder.parseHeader(badCrc));

        byte[] truncated = png(1, 1, 8, 6);
        assertThrows(IllegalArgumentException.class,
            () -> GhosttyPngDecoder.parseHeader(java.util.Arrays.copyOf(truncated, truncated.length - 1)));

        byte[] trailing = new byte[REAL_PNG.length + 1];
        System.arraycopy(REAL_PNG, 0, trailing, 0, REAL_PNG.length);
        assertThrows(IllegalArgumentException.class, () -> GhosttyPngDecoder.parseHeader(trailing));

        assertThrows(IllegalArgumentException.class,
            () -> GhosttyPngDecoder.parseHeader(pngWithRawIdat(new byte[]{1, 2, 3})));
    }

    @Test
    public void returnsNullForInvalidPngInput() {
        assertEquals(null, GhosttyPngDecoder.decode(null));
        assertEquals(null, GhosttyPngDecoder.decode(new byte[0]));
        assertEquals(null, GhosttyPngDecoder.decode(new byte[]{1, 2, 3, 4, 5, 6, 7, 8}));
    }

    private static byte[] png(int width, int height, int bitDepth, int colorType) {
        return png(width, height, bitDepth, colorType, 0, 0, 0);
    }

    private static byte[] png(int width, int height, int bitDepth, int colorType,
                              int compression, int filter, int interlace) {
        long rawSize = expectedRawSize(width, height, bitDepth, colorType, interlace);
        byte[] idat = rawSize >= 0 && rawSize <= 20L * 1024 * 1024
            ? deflateZeros(rawSize) : new byte[]{0};
        return pngWithRawIdat(width, height, bitDepth, colorType, compression, filter, interlace, idat);
    }

    private static byte[] pngWithRawIdat(byte[] idat) {
        return pngWithRawIdat(1, 1, 8, 6, 0, 0, 0, idat);
    }

    private static byte[] pngWithRawIdat(int width, int height, int bitDepth, int colorType,
                                         int compression, int filter, int interlace,
                                         byte[] idat) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        write(out, SIGNATURE);
        write(out, chunk("IHDR", ihdr(width, height, bitDepth, colorType, compression, filter, interlace)));
        write(out, chunk("IDAT", idat));
        write(out, chunk("IEND", new byte[0]));
        return out.toByteArray();
    }

    private static long expectedRawSize(int width, int height, int bitDepth, int colorType, int interlace) {
        if (width <= 0 || height <= 0 || interlace != 0) return -1;
        int channels;
        switch (colorType) {
            case 0:
            case 3:
                channels = 1;
                break;
            case 2:
                channels = 3;
                break;
            case 4:
                channels = 2;
                break;
            case 6:
                channels = 4;
                break;
            default:
                return -1;
        }
        long rowBytes = ((long) width * bitDepth * channels + 7) / 8;
        return (long) height * (1 + rowBytes);
    }

    private static byte[] deflateZeros(long length) {
        Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION);
        try {
            deflater.setInput(new byte[(int) length]);
            deflater.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            while (!deflater.finished()) {
                int count = deflater.deflate(buffer);
                out.write(buffer, 0, count);
            }
            return out.toByteArray();
        } finally {
            deflater.end();
        }
    }

    private static byte[] ihdr(int width, int height, int bitDepth, int colorType,
                               int compression, int filter, int interlace) {
        byte[] data = new byte[13];
        writeInt(data, 0, width);
        writeInt(data, 4, height);
        data[8] = (byte) bitDepth;
        data[9] = (byte) colorType;
        data[10] = (byte) compression;
        data[11] = (byte) filter;
        data[12] = (byte) interlace;
        return data;
    }

    private static byte[] chunk(String type, byte[] data) {
        byte[] typeBytes = type.getBytes(StandardCharsets.US_ASCII);
        byte[] chunk = new byte[12 + data.length];
        writeInt(chunk, 0, data.length);
        System.arraycopy(typeBytes, 0, chunk, 4, 4);
        System.arraycopy(data, 0, chunk, 8, data.length);
        CRC32 crc = new CRC32();
        crc.update(typeBytes);
        crc.update(data);
        writeInt(chunk, 8 + data.length, (int) crc.getValue());
        return chunk;
    }

    private static void writeInt(byte[] target, int offset, int value) {
        target[offset] = (byte) (value >>> 24);
        target[offset + 1] = (byte) (value >>> 16);
        target[offset + 2] = (byte) (value >>> 8);
        target[offset + 3] = (byte) value;
    }

    private static void write(ByteArrayOutputStream out, byte[] bytes) {
        out.write(bytes, 0, bytes.length);
    }
}
