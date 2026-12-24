package com.termux.view.kitty;

import com.termux.terminal.graphics.ImagePixels;

import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;

/** Pure JVM PNG signature, IHDR, chunk-structure, and size-limit validation. */
public final class KittyPngParser {
    /** Compressed PNG input cap, matching the decoded byte budget. */
    public static final int MAX_ENCODED_BYTES = ImagePixels.MAX_DATA_BYTES;

    private static final byte[] SIGNATURE = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};
    private static final int CHUNK_HEADER_BYTES = 8;
    private static final int CHUNK_CRC_BYTES = 4;
    private static final int IHDR_DATA_BYTES = 13;

    private KittyPngParser() {}

    /** Validates PNG structure and size limits, returning the IHDR dimensions. */
    public static Header parse(byte[] pngBytes) {
        if (pngBytes == null) throw new IllegalArgumentException("PNG data is null");
        if (pngBytes.length > MAX_ENCODED_BYTES)
            throw new IllegalArgumentException("PNG input exceeds byte limit");
        if (pngBytes.length < SIGNATURE.length + CHUNK_HEADER_BYTES + IHDR_DATA_BYTES + CHUNK_CRC_BYTES)
            throw new IllegalArgumentException("PNG data is truncated");
        for (int i = 0; i < SIGNATURE.length; i++) {
            if (pngBytes[i] != SIGNATURE[i])
                throw new IllegalArgumentException("Invalid PNG signature");
        }

        Header header = null;
        boolean sawIdat = false;
        boolean sawIend = false;
        int offset = SIGNATURE.length;
        while (offset < pngBytes.length) {
            if (pngBytes.length - offset < CHUNK_HEADER_BYTES)
                throw new IllegalArgumentException("Truncated PNG chunk header");
            long dataLength = readUnsignedInt(pngBytes, offset);
            if (dataLength > pngBytes.length - offset - CHUNK_HEADER_BYTES - CHUNK_CRC_BYTES)
                throw new IllegalArgumentException("Truncated PNG chunk");

            int typeOffset = offset + 4;
            int dataOffset = typeOffset + 4;
            int dataLengthInt = (int) dataLength;
            int crcOffset = dataOffset + dataLengthInt;
            verifyChunkType(pngBytes, typeOffset);
            verifyChunkCrc(pngBytes, typeOffset, crcOffset);
            String type = new String(pngBytes, typeOffset, 4, StandardCharsets.US_ASCII);

            if (header == null) {
                if (!"IHDR".equals(type) || dataLengthInt != IHDR_DATA_BYTES)
                    throw new IllegalArgumentException("PNG does not start with a valid IHDR chunk");
                header = parseIhdr(pngBytes, dataOffset);
            } else if ("IHDR".equals(type)) {
                throw new IllegalArgumentException("Duplicate PNG IHDR chunk");
            } else if ("IDAT".equals(type)) {
                sawIdat = true;
            } else if ("IEND".equals(type)) {
                if (dataLengthInt != 0)
                    throw new IllegalArgumentException("Invalid PNG IEND chunk");
                sawIend = true;
                offset = crcOffset + CHUNK_CRC_BYTES;
                if (offset != pngBytes.length)
                    throw new IllegalArgumentException("Trailing bytes after PNG IEND");
                break;
            }
            offset = crcOffset + CHUNK_CRC_BYTES;
        }
        if (!sawIdat || !sawIend)
            throw new IllegalArgumentException("PNG is missing IDAT or IEND");
        return header;
    }

    private static Header parseIhdr(byte[] data, int offset) {
        long width = readUnsignedInt(data, offset);
        long height = readUnsignedInt(data, offset + 4);
        if (width == 0 || height == 0)
            throw new IllegalArgumentException("Invalid PNG dimensions");
        if (width > ImagePixels.MAX_DIMENSION || height > ImagePixels.MAX_DIMENSION)
            throw new IllegalArgumentException("PNG dimensions exceed limit");
        long pixelCount = width * height;
        if (pixelCount > ImagePixels.MAX_PIXEL_COUNT)
            throw new IllegalArgumentException("PNG exceeds pixel limit");
        if (pixelCount * 4L > ImagePixels.MAX_DATA_BYTES)
            throw new IllegalArgumentException("PNG exceeds decoded byte limit");

        int bitDepth = data[offset + 8] & 0xff;
        int colorType = data[offset + 9] & 0xff;
        int compression = data[offset + 10] & 0xff;
        int filter = data[offset + 11] & 0xff;
        int interlace = data[offset + 12] & 0xff;
        if (!isValidColorDepth(colorType, bitDepth))
            throw new IllegalArgumentException("Invalid PNG color type or bit depth");
        if (compression != 0 || filter != 0 || (interlace != 0 && interlace != 1))
            throw new IllegalArgumentException("Unsupported PNG compression, filter, or interlace");
        return new Header((int) width, (int) height);
    }

    private static boolean isValidColorDepth(int colorType, int bitDepth) {
        switch (colorType) {
            case 0:
                return bitDepth == 1 || bitDepth == 2 || bitDepth == 4 || bitDepth == 8 || bitDepth == 16;
            case 2:
            case 4:
            case 6:
                return bitDepth == 8 || bitDepth == 16;
            case 3:
                return bitDepth == 1 || bitDepth == 2 || bitDepth == 4 || bitDepth == 8;
            default:
                return false;
        }
    }

    private static void verifyChunkType(byte[] data, int typeOffset) {
        for (int i = typeOffset; i < typeOffset + 4; i++) {
            int value = data[i] & 0xff;
            boolean letter = (value >= 'A' && value <= 'Z') || (value >= 'a' && value <= 'z');
            if (!letter) throw new IllegalArgumentException("Invalid PNG chunk type");
        }
    }

    private static void verifyChunkCrc(byte[] data, int typeOffset, int crcOffset) {
        CRC32 crc = new CRC32();
        crc.update(data, typeOffset, crcOffset - typeOffset);
        if (crc.getValue() != readUnsignedInt(data, crcOffset))
            throw new IllegalArgumentException("Invalid PNG chunk CRC");
    }

    private static long readUnsignedInt(byte[] data, int offset) {
        return ((long) (data[offset] & 0xff) << 24)
            | ((long) (data[offset + 1] & 0xff) << 16)
            | ((long) (data[offset + 2] & 0xff) << 8)
            | (long) (data[offset + 3] & 0xff);
    }

    /** Validated IHDR dimensions. */
    public static final class Header {
        private final int width;
        private final int height;

        private Header(int width, int height) {
            this.width = width;
            this.height = height;
        }

        public int getWidth() {
            return width;
        }

        public int getHeight() {
            return height;
        }
    }
}
