package com.termux.view.kitty;

import com.termux.terminal.graphics.ImagePixels;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.zip.CRC32;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class KittyPngParserTest {
    private static final byte[] SIGNATURE = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};

    @Test
    public void parsesValidPngAndRealFixture() {
        KittyPngParser.Header header = KittyPngParser.parse(png(2, 3, 8, 6));
        assertEquals(2, header.getWidth());
        assertEquals(3, header.getHeight());

        byte[] realPng = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==");
        KittyPngParser.Header realHeader = KittyPngParser.parse(realPng);
        assertEquals(1, realHeader.getWidth());
        assertEquals(1, realHeader.getHeight());
    }

    @Test
    public void acceptsAncillaryChunksAndSplitIdat() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        write(out, SIGNATURE);
        write(out, chunk("IHDR", ihdr(4, 5, 8, 2)));
        write(out, chunk("tEXt", "Comment\0fixture".getBytes(StandardCharsets.US_ASCII)));
        write(out, chunk("IDAT", new byte[]{1, 2}));
        write(out, chunk("IDAT", new byte[]{3}));
        write(out, chunk("IEND", new byte[0]));

        KittyPngParser.Header header = KittyPngParser.parse(out.toByteArray());
        assertEquals(4, header.getWidth());
        assertEquals(5, header.getHeight());
    }

    @Test
    public void acceptsAbsoluteDimensionAndPixelLimits() {
        KittyPngParser.Header header = KittyPngParser.parse(png(4096, 512, 8, 6));
        assertEquals(4096, header.getWidth());
        assertEquals(512, header.getHeight());
    }

    @Test
    public void rejectsNullOrTruncatedInput() {
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(null));
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(new byte[7]));
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(new byte[32]));
    }

    @Test
    public void rejectsInvalidSignature() {
        byte[] png = png(1, 1, 8, 6);
        png[1] = 0;
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(png));
    }

    @Test
    public void rejectsEncodedInputOverByteLimit() {
        byte[] png = new byte[KittyPngParser.MAX_ENCODED_BYTES + 1];
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(png));
    }

    @Test
    public void rejectsMalformedIhdrChunk() {
        byte[] badType = replaceIhdr("IHDX", ihdr(1, 1, 8, 6));
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(badType));

        byte[] badLength = replaceIhdr("IHDR", new byte[12]);
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(badLength));

        byte[] badCrc = png(1, 1, 8, 6);
        badCrc[8 + 8 + 13 + 1] ^= 1;
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(badCrc));

        ByteArrayOutputStream noIhdrFirst = new ByteArrayOutputStream();
        write(noIhdrFirst, SIGNATURE);
        write(noIhdrFirst, chunk("tEXt", new byte[0]));
        write(noIhdrFirst, chunk("IHDR", ihdr(1, 1, 8, 6)));
        write(noIhdrFirst, chunk("IDAT", new byte[0]));
        write(noIhdrFirst, chunk("IEND", new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(noIhdrFirst.toByteArray()));

        ByteArrayOutputStream duplicateIhdr = new ByteArrayOutputStream();
        write(duplicateIhdr, SIGNATURE);
        write(duplicateIhdr, chunk("IHDR", ihdr(1, 1, 8, 6)));
        write(duplicateIhdr, chunk("IHDR", ihdr(1, 1, 8, 6)));
        write(duplicateIhdr, chunk("IDAT", new byte[0]));
        write(duplicateIhdr, chunk("IEND", new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(duplicateIhdr.toByteArray()));
    }

    @Test
    public void rejectsDimensionZeroHighBitAndLimits() {
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(png(0, 1, 8, 6)));
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(png(1, 0, 8, 6)));
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(png(ImagePixels.MAX_DIMENSION + 1, 1, 8, 6)));
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(png(1, ImagePixels.MAX_DIMENSION + 1, 8, 6)));
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(png(-1, 1, 8, 6)));
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(png(4096, 513, 8, 6)));
    }

    @Test
    public void rejectsInvalidColorDepthCombinations() {
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(png(1, 1, 4, 2)));
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(png(1, 1, 16, 3)));
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(png(1, 1, 1, 6)));
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(png(1, 1, 8, 5)));
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(png(1, 1, 3, 0)));
    }

    @Test
    public void rejectsUnsupportedCompressionFilterAndInterlace() {
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(png(1, 1, 8, 6, 1, 0, 0)));
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(png(1, 1, 8, 6, 0, 1, 0)));
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(png(1, 1, 8, 6, 0, 0, 2)));
        assertEquals(1, KittyPngParser.parse(png(1, 1, 8, 6, 0, 0, 1)).getWidth());
    }

    @Test
    public void rejectsBrokenChunkStructure() {
        ByteArrayOutputStream missingIdat = new ByteArrayOutputStream();
        write(missingIdat, SIGNATURE);
        write(missingIdat, chunk("IHDR", ihdr(1, 1, 8, 6)));
        write(missingIdat, chunk("IEND", new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(missingIdat.toByteArray()));

        ByteArrayOutputStream missingIend = new ByteArrayOutputStream();
        write(missingIend, SIGNATURE);
        write(missingIend, chunk("IHDR", ihdr(1, 1, 8, 6)));
        write(missingIend, chunk("IDAT", new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(missingIend.toByteArray()));

        ByteArrayOutputStream trailingAfterIend = new ByteArrayOutputStream();
        write(trailingAfterIend, png(1, 1, 8, 6));
        trailingAfterIend.write(0);
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(trailingAfterIend.toByteArray()));

        ByteArrayOutputStream nonzeroIend = new ByteArrayOutputStream();
        write(nonzeroIend, SIGNATURE);
        write(nonzeroIend, chunk("IHDR", ihdr(1, 1, 8, 6)));
        write(nonzeroIend, chunk("IDAT", new byte[0]));
        write(nonzeroIend, chunk("IEND", new byte[]{1}));
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(nonzeroIend.toByteArray()));

        ByteArrayOutputStream badChunkType = new ByteArrayOutputStream();
        write(badChunkType, SIGNATURE);
        write(badChunkType, chunk("IHDR", ihdr(1, 1, 8, 6)));
        write(badChunkType, chunk("ID4T", new byte[0]));
        write(badChunkType, chunk("IEND", new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(badChunkType.toByteArray()));

        ByteArrayOutputStream badChunkCrc = new ByteArrayOutputStream();
        write(badChunkCrc, SIGNATURE);
        write(badChunkCrc, chunk("IHDR", ihdr(1, 1, 8, 6)));
        byte[] chunk = chunk("IDAT", new byte[]{7});
        chunk[chunk.length - 1] ^= 1;
        write(badChunkCrc, chunk);
        write(badChunkCrc, chunk("IEND", new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> KittyPngParser.parse(badChunkCrc.toByteArray()));

        byte[] truncated = png(1, 1, 8, 6);
        assertThrows(IllegalArgumentException.class,
            () -> KittyPngParser.parse(java.util.Arrays.copyOf(truncated, truncated.length - 1)));
    }

    private static byte[] png(int width, int height, int bitDepth, int colorType) {
        return png(width, height, bitDepth, colorType, 0, 0, 0);
    }

    private static byte[] png(int width, int height, int bitDepth, int colorType,
                              int compression, int filter, int interlace) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        write(out, SIGNATURE);
        write(out, chunk("IHDR", ihdr(width, height, bitDepth, colorType, compression, filter, interlace)));
        write(out, chunk("IDAT", new byte[]{0}));
        write(out, chunk("IEND", new byte[0]));
        return out.toByteArray();
    }

    private static byte[] ihdr(int width, int height, int bitDepth, int colorType) {
        return ihdr(width, height, bitDepth, colorType, 0, 0, 0);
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

    private static byte[] replaceIhdr(String type, byte[] data) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        write(out, SIGNATURE);
        write(out, chunk(type, data));
        write(out, chunk("IEND", new byte[0]));
        return out.toByteArray();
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
