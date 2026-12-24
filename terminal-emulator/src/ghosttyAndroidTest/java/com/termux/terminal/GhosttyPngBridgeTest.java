package com.termux.terminal;

import android.util.Base64;

import com.termux.terminal.graphics.GraphicsFrame;
import com.termux.terminal.graphics.ImageFormat;
import com.termux.terminal.graphics.ImagePixels;
import com.termux.terminal.graphics.ImagePlacement;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

import junit.framework.TestCase;

public class GhosttyPngBridgeTest extends TestCase {
    private static final String PNG_1X1_BASE64 =
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP4z8DwHwAFAAH/VscvDQAAAABJRU5ErkJggg==";
    private static final byte[] SIGNATURE = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};

    private static void feed(GhosttyVt vt, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        vt.feed(bytes, 0, bytes.length);
    }

    private static byte[] pngBytes(String base64) {
        return Base64.decode(base64, Base64.DEFAULT);
    }

    private static void feedPng(GhosttyVt vt, int imageId, byte[] png, int quiet) {
        String encoded = Base64.encodeToString(png, Base64.NO_WRAP);
        feed(vt, "\033_Ga=T,f=100,i=" + imageId + ",q=" + quiet + ";" + encoded + "\033\\");
    }

    private static ImagePlacement find(GraphicsFrame frame, long imageId) {
        for (ImagePlacement placement : frame.getPlacements()) {
            if (placement.getImageId() == imageId) return placement;
        }
        return null;
    }

    private static byte[] fetch(GhosttyVt vt, long imageId) {
        GraphicsFrame frame = vt.prepareGraphics(0);
        ImagePlacement placement = find(frame, imageId);
        assertNotNull("Missing placement for image " + imageId, placement);
        ImagePixels pixels = vt.fetchImage(ImagePlacement.PROTOCOL_KITTY, imageId,
            placement.getImageGeneration(), 0);
        assertNotNull("Missing pixels for image " + imageId, pixels);
        assertEquals(ImageFormat.RGBA, pixels.getFormat());
        return pixels.getBytes();
    }

    private static void assertBytes(byte[] expected, byte[] actual) {
        assertEquals(expected.length, actual.length);
        for (int i = 0; i < expected.length; i++) assertEquals(expected[i], actual[i]);
    }

    private static void expectErrorReply(GhosttyVt vt) {
        byte[] reply = vt.drainReplies();
        assertTrue(reply.length >= 4);
        assertEquals(0x1b, reply[0] & 0xff);
        assertEquals('_', reply[1] & 0xff);
        assertEquals('G', reply[2] & 0xff);
    }

    public void testValidPngChunkedZlibAndPlatformFailures() {
        byte[] png = pngBytes(PNG_1X1_BASE64);
        byte[] semiTransparent = png(2, 2, new byte[]{
            0x00, (byte) 0x80, 0x40, 0x20, 0x7f, (byte) 0xff, (byte) 0xff, 0x00, 0x00,
            0x00, 0x01, 0x02, 0x03, 0x04, (byte) 0xfe, (byte) 0xdc, (byte) 0xba, (byte) 0x98,
        });
        byte[] corruptCrc = png.clone();
        corruptCrc[8 + 8 + 13 + 1] ^= 1;
        byte[] badZlib = pngWithRawIdat(new byte[]{1, 2, 3});

        try (GhosttyVt vt = new GhosttyVt(20, 10, 8, 16)) {
            feed(vt, "\033_Ga=T,f=100,i=9,q=2;" + PNG_1X1_BASE64 + "\033\\");
            assertBytes(new byte[]{(byte) 255, 0, 0, (byte) 255}, fetch(vt, 9));

            feed(vt, "\033_Ga=T,f=100,i=10,m=1,q=2;" + PNG_1X1_BASE64.substring(0, 32) + "\033\\");
            feed(vt, "\033_Gm=0,i=10,q=2;" + PNG_1X1_BASE64.substring(32) + "\033\\");
            assertBytes(new byte[]{(byte) 255, 0, 0, (byte) 255}, fetch(vt, 10));

            byte[] zlib = deflate(png);
            feed(vt, "\033_Ga=T,f=100,o=z,i=11,q=2;"
                + Base64.encodeToString(zlib, Base64.NO_WRAP) + "\033\\");
            assertBytes(new byte[]{(byte) 255, 0, 0, (byte) 255}, fetch(vt, 11));

            feedPng(vt, 20, semiTransparent, 2);
            assertBytes(new byte[]{
                (byte) 0x80, 0x40, 0x20, 0x7f, (byte) 0xff, (byte) 0xff, 0x00, 0x00,
                0x01, 0x02, 0x03, 0x04, (byte) 0xfe, (byte) 0xdc, (byte) 0xba, (byte) 0x98,
            }, fetch(vt, 20));

            feedPng(vt, 12, corruptCrc, 1);
            expectErrorReply(vt);
            feedPng(vt, 13, oversizedHeader(), 1);
            expectErrorReply(vt);
            assertNull(GhosttyPngDecoder.decode(badZlib));
            feedPng(vt, 18, badZlib, 1);
            expectErrorReply(vt);

            GraphicsFrame frame = vt.prepareGraphics(0);
            assertNull(find(frame, 12));
            assertNull(find(frame, 13));
            assertNull(find(frame, 18));
            assertNotNull(find(frame, 9));
            assertBytes(new byte[]{(byte) 255, 0, 0, (byte) 255}, fetch(vt, 9));
        }
    }

    public void testDecodesRgbGrayPaletteAndInterlacedPng() {
        byte[] rgb = pngBytes(
            "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAFklEQVR42mMQVDJ2CU1jKO+YuWr3GQAZnwUvL6oO8QAAAABJRU5ErkJggg==");
        byte[] gray = pngBytes(
            "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAAAAABX3VL4AAAADklEQVR42mNgqGdo+A8ABAEB/1dECrMAAAAASUVORK5CYII=");
        byte[] palette = pngBytes(
            "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACAgMAAAAP2OW3AAAADFBMVEX/AAAA/wAAAP///wDWAo97AAAADElEQVR42mMQYNgAAADkAMEZVTv7AAAAAElFTkSuQmCC");
        byte[] interlaced = pngBytes(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAFoEvQfAAAADUlEQVR42mP4z8DwHwAFAAH/VscvDQAAAABJRU5ErkJggg==");
        try (GhosttyVt vt = new GhosttyVt(20, 10, 8, 16)) {
            feedPng(vt, 30, rgb, 2);
            assertBytes(new byte[]{
                0x11, 0x22, 0x33, (byte) 0xff, 0x44, 0x55, 0x66, (byte) 0xff,
                0x77, (byte) 0x88, (byte) 0x99, (byte) 0xff,
                (byte) 0xaa, (byte) 0xbb, (byte) 0xcc, (byte) 0xff,
            }, fetch(vt, 30));
            feedPng(vt, 31, gray, 2);
            assertBytes(new byte[]{
                0, 0, 0, (byte) 0xff, 0x7f, 0x7f, 0x7f, (byte) 0xff,
                (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0xff,
                (byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff,
            }, fetch(vt, 31));
            feedPng(vt, 32, palette, 2);
            assertBytes(new byte[]{
                (byte) 0xff, 0, 0, (byte) 0xff, 0, (byte) 0xff, 0, (byte) 0xff,
                0, 0, (byte) 0xff, (byte) 0xff,
                (byte) 0xff, (byte) 0xff, 0, (byte) 0xff,
            }, fetch(vt, 32));
            feedPng(vt, 33, interlaced, 2);
            assertBytes(new byte[]{(byte) 255, 0, 0, (byte) 255}, fetch(vt, 33));
        }
    }

    private static byte[] oversizedHeader() {
        byte[] header = new byte[33];
        System.arraycopy(SIGNATURE, 0, header, 0, SIGNATURE.length);
        header[11] = 13;
        header[12] = 'I';
        header[13] = 'H';
        header[14] = 'D';
        header[15] = 'R';
        header[16] = 0;
        header[17] = 0;
        header[18] = 0x10;
        header[19] = 0x01; // width 4097
        header[23] = 1;
        header[24] = 8;
        header[25] = 6;
        return header;
    }

    private static byte[] deflate(byte[] input) {
        Deflater deflater = new Deflater();
        try {
            deflater.setInput(input);
            deflater.finish();
            byte[] buffer = new byte[input.length + 64];
            int length = 0;
            while (!deflater.finished()) {
                if (length == buffer.length) buffer = java.util.Arrays.copyOf(buffer, buffer.length * 2);
                length += deflater.deflate(buffer, length, buffer.length - length);
            }
            return java.util.Arrays.copyOf(buffer, length);
        } finally {
            deflater.end();
        }
    }

    private static byte[] png(int width, int height, byte[] rawScanlines) {
        return pngWithRawIdat(width, height, deflate(rawScanlines));
    }

    private static byte[] pngWithRawIdat(byte[] idat) {
        return pngWithRawIdat(1, 1, idat);
    }

    private static byte[] pngWithRawIdat(int width, int height, byte[] idat) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(SIGNATURE, 0, SIGNATURE.length);
        byte[] ihdr = new byte[13];
        ihdr[0] = (byte) (width >>> 24);
        ihdr[1] = (byte) (width >>> 16);
        ihdr[2] = (byte) (width >>> 8);
        ihdr[3] = (byte) width;
        ihdr[4] = (byte) (height >>> 24);
        ihdr[5] = (byte) (height >>> 16);
        ihdr[6] = (byte) (height >>> 8);
        ihdr[7] = (byte) height;
        ihdr[8] = 8;
        ihdr[9] = 6;
        writeChunk(out, "IHDR", ihdr);
        writeChunk(out, "IDAT", idat);
        writeChunk(out, "IEND", new byte[0]);
        return out.toByteArray();
    }

    private static void writeChunk(ByteArrayOutputStream out, String type, byte[] data) {
        byte[] typeBytes = type.getBytes(StandardCharsets.US_ASCII);
        writeInt(out, data.length);
        out.write(typeBytes, 0, typeBytes.length);
        out.write(data, 0, data.length);
        CRC32 crc = new CRC32();
        crc.update(typeBytes);
        crc.update(data);
        writeInt(out, (int) crc.getValue());
    }

    private static void writeInt(ByteArrayOutputStream out, int value) {
        out.write((value >>> 24) & 0xff);
        out.write((value >>> 16) & 0xff);
        out.write((value >>> 8) & 0xff);
        out.write(value & 0xff);
    }
}
