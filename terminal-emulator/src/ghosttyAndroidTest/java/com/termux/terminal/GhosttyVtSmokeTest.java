package com.termux.terminal;

import java.nio.charset.StandardCharsets;
import junit.framework.TestCase;

public class GhosttyVtSmokeTest extends TestCase {
    private static void feed(GhosttyVt vt, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        vt.feed(bytes, 0, bytes.length);
    }

    private static int cell(int[] frame, int x, int y) {
        return 5 + (y * frame[0] + x) * 6;
    }

    private static void text(int[] frame, int x, int y, int... points) {
        int c = cell(frame, x, y);
        assertTrue(frame.length >= 5 + frame[0] * frame[1] * 6);
        assertEquals(points.length, frame[c + 1]);
        if (points.length > 0) assertTrue(frame[c] >= 5 + frame[0] * frame[1] * 6);
        assertTrue(frame[c] >= 0 && frame[c] <= frame.length - points.length);
        for (int i = 0; i < points.length; i++) assertEquals(points[i], frame[frame[c] + i]);
    }

    public void testContentAndSnapshotLifetime() {
        int[] frame;
        try (GhosttyVt vt = new GhosttyVt(10, 4)) {
            byte[] bytes = {(byte) 0xe4, (byte) 0xb8, (byte) 0xad, 'A', (byte) 0xcc, (byte) 0x81};
            vt.feed(bytes, 0, 2);
            vt.feed(bytes, 2, 3);
            vt.feed(bytes, 5, 1);
            feed(vt, "\033[2;");
            feed(vt, "3H\033[1;38;5;123;48;2;12;34;56mZ");
            frame = vt.snapshot();
            text(frame, 0, 0, 0x4e2d);
            assertEquals(2, frame[cell(frame, 0, 0) + 2]);
            assertEquals(0, frame[cell(frame, 1, 0) + 2]);
            text(frame, 2, 0, 'A', 0x301);
            assertEquals(1, frame[cell(frame, 2, 0) + 2]);
            assertEquals(0, frame[cell(frame, 2, 0) + 3] & 1);
            text(frame, 2, 1, 'Z');
            int c = cell(frame, 2, 1);
            assertEquals(1, frame[c + 3] & 1);
            assertEquals(0x01000000 | 123, frame[c + 4]);
            assertEquals(0x0c2238, frame[c + 5]);
            assertEquals(3, frame[2]);
            assertEquals(1, frame[3]);
            assertEquals(1, frame[4]);
            feed(vt, "\033[?25l");
            assertEquals(0, vt.snapshot()[4]);
            feed(vt, "\033[?25h");
            vt.resize(12, 5);
            int[] resized = vt.snapshot();
            assertEquals(12, resized[0]);
            assertEquals(5, resized[1]);
            assertEquals(1, resized[4]);
        }
        text(frame, 2, 1, 'Z');
        assertEquals(10, frame[0]);
        assertEquals(4, frame[1]);
        assertEquals(1, frame[4]);
    }

    public void testRepliesInstancesAndOverflow() {
        try (GhosttyVt a = new GhosttyVt(10, 4);
             GhosttyVt b = new GhosttyVt(10, 4)) {
            feed(a, "X\033[6n");
            byte[] expected = "\033[1;2R".getBytes(StandardCharsets.UTF_8);
            byte[] reply = a.drainReplies();
            assertEquals(expected.length, reply.length);
            for (int i = 0; i < expected.length; i++) assertEquals(expected[i], reply[i]);
            assertEquals(0, a.drainReplies().length);
            assertEquals(0, b.drainReplies().length);
            feed(b, "Y");
            int[] frame = a.snapshot();
            text(frame, 0, 0, 'X');
            assertEquals(-1, frame[cell(frame, 0, 0) + 4]);
            assertEquals(-1, frame[cell(frame, 0, 0) + 5]);
            text(b.snapshot(), 0, 0, 'Y');
            byte[] requests = new byte[4 * 700];
            for (int i = 0; i < 700; i++) {
                requests[i * 4] = 27;
                requests[i * 4 + 1] = '[';
                requests[i * 4 + 2] = '6';
                requests[i * 4 + 3] = 'n';
            }
            for (int i = 0; i < 2; i++) a.feed(requests, 0, 341 * 4);
            reply = a.drainReplies();
            assertEquals(4092, reply.length);
            for (int i = 0; i < 682; i++) {
                for (int j = 0; j < expected.length; j++) assertEquals(expected[j], reply[i * 6 + j]);
            }
            assertEquals(0, a.drainReplies().length);
            for (int i = 0; i < 2; i++) a.feed(requests, 0, 341 * 4);
            try {
                a.feed(requests, 0, 4);
                fail("expected accumulated reply overflow");
            } catch (IllegalStateException expectedOverflow) {
                assertEquals(0, a.drainReplies().length);
            }
            feed(a, "\033[6n");
            reply = a.drainReplies();
            assertEquals(expected.length, reply.length);
            for (int i = 0; i < expected.length; i++) assertEquals(expected[i], reply[i]);
            assertEquals(0, a.drainReplies().length);
            try {
                a.feed(requests, 0, requests.length);
                fail("expected reply overflow");
            } catch (IllegalStateException expectedOverflow) {
                assertEquals(0, a.drainReplies().length);
            }
        }
    }

    public void testAlternateScreen() {
        GhosttyVt vt = new GhosttyVt(10, 4);
        try {
            feed(vt, "P\033[?1049h\033[HA");
            text(vt.snapshot(), 0, 0, 'A');
            feed(vt, "\033[?1049l");
            text(vt.snapshot(), 0, 0, 'P');
        } finally {
            vt.close();
        }
    }

    public void testBoundsAndClose() {
        try {
            new GhosttyVt(0, 4);
            fail("expected invalid dimensions");
        } catch (IllegalArgumentException expected) { }
        GhosttyVt vt = new GhosttyVt(10, 4);
        try {
            try {
                vt.resize(10, 0);
                fail("expected invalid dimensions");
            } catch (IllegalArgumentException expected) { }
            byte[] bytes = {1, 2};
            try {
                vt.feed(bytes, -1, 1);
                fail("expected invalid offset");
            } catch (IndexOutOfBoundsException expected) { }
            try {
                vt.feed(bytes, 1, 2);
                fail("expected invalid length");
            } catch (IndexOutOfBoundsException expected) { }
            try {
                vt.feed(bytes, 1, Integer.MAX_VALUE);
                fail("expected overflowing range");
            } catch (IndexOutOfBoundsException expected) { }
        } finally {
            vt.close();
        }
        vt.close();
        try {
            vt.feed(new byte[0], 0, 0);
            fail("expected closed instance");
        } catch (IllegalStateException expected) { }
        try {
            vt.resize(10, 4);
            fail("expected closed instance");
        } catch (IllegalStateException expected) { }
        try {
            vt.snapshot();
            fail("expected closed instance");
        } catch (IllegalStateException expected) { }
        try {
            vt.drainReplies();
            fail("expected closed instance");
        } catch (IllegalStateException expected) { }
    }
}
