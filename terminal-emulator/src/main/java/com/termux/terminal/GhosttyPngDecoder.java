package com.termux.terminal;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import com.termux.terminal.graphics.ImagePixels;

import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/** Bounded Android BitmapFactory PNG decoder for the native Ghostty sys callback. */
public final class GhosttyPngDecoder {
    /** Encoded PNG input cap, matching the decoded RGBA byte budget. */
    public static final int MAX_ENCODED_BYTES = ImagePixels.MAX_DATA_BYTES;

    private static final byte[] SIGNATURE = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};

    private GhosttyPngDecoder() {}

    /**
     * Decodes a PNG into unpremultiplied RGBA pixels, or returns null when the input is
     * malformed, exceeds limits, or the platform decoder fails.
     */
    public static byte[] decode(byte[] pngBytes) {
        try {
            Header header = parseHeader(pngBytes);
            int width = header.width;
            int height = header.height;
            long pixelCount = (long) width * height;
            if (pixelCount > ImagePixels.MAX_PIXEL_COUNT ||
                pixelCount * 4L > ImagePixels.MAX_DATA_BYTES)
                return null;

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
                return argbToRgba(argb);
            } finally {
                if (bitmap != null) bitmap.recycle();
            }
        } catch (Exception | OutOfMemoryError failure) {
            return null;
        }
    }

    /** Converts unpremultiplied ARGB_8888 pixels to unpremultiplied RGBA bytes. */
    static byte[] argbToRgba(int[] argb) {
        if (argb == null || argb.length > ImagePixels.MAX_PIXEL_COUNT ||
            (long) argb.length * 4L > ImagePixels.MAX_DATA_BYTES)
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

    /** Validates PNG structure and size limits, returning the IHDR dimensions. */
    static Header parseHeader(byte[] pngBytes) {
        if (pngBytes == null) throw new IllegalArgumentException("PNG data is null");
        if (pngBytes.length > MAX_ENCODED_BYTES)
            throw new IllegalArgumentException("PNG input exceeds byte limit");
        if (pngBytes.length < SIGNATURE.length + 8 + 13 + 4)
            throw new IllegalArgumentException("PNG data is truncated");
        for (int i = 0; i < SIGNATURE.length; i++) {
            if (pngBytes[i] != SIGNATURE[i])
                throw new IllegalArgumentException("Invalid PNG signature");
        }

        Header header = null;
        boolean sawIdat = false;
        boolean sawIend = false;
        Inflater inflater = null;
        long expectedInflated = 0;
        long inflated = 0;
        boolean zlibFinished = false;
        byte[] inflateBuffer = new byte[4096];
        try {
            int offset = SIGNATURE.length;
            while (offset < pngBytes.length) {
                if (pngBytes.length - offset < 8)
                    throw new IllegalArgumentException("Truncated PNG chunk header");
                long dataLength = readUnsignedInt(pngBytes, offset);
                if (dataLength > pngBytes.length - offset - 8 - 4)
                    throw new IllegalArgumentException("Truncated PNG chunk");

                int typeOffset = offset + 4;
                int dataOffset = typeOffset + 4;
                int dataLengthInt = (int) dataLength;
                int crcOffset = dataOffset + dataLengthInt;
                verifyChunkType(pngBytes, typeOffset);
                verifyChunkCrc(pngBytes, typeOffset, crcOffset);
                String type = new String(pngBytes, typeOffset, 4, StandardCharsets.US_ASCII);

                if (header == null) {
                    if (!"IHDR".equals(type) || dataLengthInt != 13)
                        throw new IllegalArgumentException("PNG does not start with a valid IHDR chunk");
                    header = parseIhdr(pngBytes, dataOffset);
                    expectedInflated = expectedInflatedBytes(header);
                } else if ("IHDR".equals(type)) {
                    throw new IllegalArgumentException("Duplicate PNG IHDR chunk");
                } else if ("IDAT".equals(type)) {
                    sawIdat = true;
                    if (dataLengthInt > 0) {
                        if (zlibFinished)
                            throw new IllegalArgumentException("Trailing data in PNG IDAT stream");
                        if (inflater == null) inflater = new Inflater();
                        inflater.setInput(pngBytes, dataOffset, dataLengthInt);
                        while (true) {
                            int produced;
                            try {
                                produced = inflater.inflate(inflateBuffer);
                            } catch (DataFormatException invalid) {
                                throw new IllegalArgumentException("Invalid PNG IDAT stream", invalid);
                            }
                            if (produced > 0) {
                                inflated += produced;
                                if (inflated > expectedInflated)
                                    throw new IllegalArgumentException("PNG IDAT exceeds expected size");
                            }
                            if (inflater.finished()) {
                                zlibFinished = true;
                                if (inflater.getRemaining() != 0)
                                    throw new IllegalArgumentException("Trailing data in PNG IDAT stream");
                                break;
                            }
                            if (inflater.needsDictionary())
                                throw new IllegalArgumentException("PNG IDAT requires a preset dictionary");
                            if (inflater.needsInput()) break;
                            if (produced == 0)
                                throw new IllegalArgumentException("Stalled PNG IDAT stream");
                        }
                    }
                } else if ("IEND".equals(type)) {
                    if (dataLengthInt != 0)
                        throw new IllegalArgumentException("Invalid PNG IEND chunk");
                    sawIend = true;
                    offset = crcOffset + 4;
                    if (offset != pngBytes.length)
                        throw new IllegalArgumentException("Trailing bytes after PNG IEND");
                    break;
                }
                offset = crcOffset + 4;
            }
            if (!sawIdat || !sawIend)
                throw new IllegalArgumentException("PNG is missing IDAT or IEND");
            if (inflater == null || !zlibFinished || inflated != expectedInflated)
                throw new IllegalArgumentException("Incomplete PNG IDAT stream");
            return header;
        } finally {
            if (inflater != null) inflater.end();
        }
    }

    private static long expectedInflatedBytes(Header header) {
        int channels;
        switch (header.colorType) {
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
                throw new IllegalArgumentException("Unsupported PNG color type");
        }
        long bitsPerPixel = (long) header.bitDepth * channels;
        if (header.interlace == 0) {
            long rowBytes = ((long) header.width * bitsPerPixel + 7) / 8;
            return (long) header.height * (1 + rowBytes);
        }
        int[] xStart = {0, 4, 0, 2, 0, 1, 0};
        int[] yStart = {0, 0, 4, 0, 2, 0, 1};
        int[] xStep = {8, 8, 4, 4, 2, 2, 1};
        int[] yStep = {8, 8, 8, 4, 4, 2, 2};
        long total = 0;
        for (int pass = 0; pass < 7; pass++) {
            int passWidth = header.width > xStart[pass]
                ? (header.width - xStart[pass] + xStep[pass] - 1) / xStep[pass] : 0;
            int passHeight = header.height > yStart[pass]
                ? (header.height - yStart[pass] + yStep[pass] - 1) / yStep[pass] : 0;
            if (passWidth == 0 || passHeight == 0) continue;
            long rowBytes = ((long) passWidth * bitsPerPixel + 7) / 8;
            total += (long) passHeight * (1 + rowBytes);
        }
        return total;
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
        return new Header((int) width, (int) height, bitDepth, colorType, interlace);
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

    static final class Header {
        final int width;
        final int height;
        final int bitDepth;
        final int colorType;
        final int interlace;

        Header(int width, int height, int bitDepth, int colorType, int interlace) {
            this.width = width;
            this.height = height;
            this.bitDepth = bitDepth;
            this.colorType = colorType;
            this.interlace = interlace;
        }
    }
}
