package com.termux.terminal;

import java.nio.charset.StandardCharsets;
import java.util.List;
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
            byte[] requests = new byte[4 * 700 + 1];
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
            requests[requests.length - 1] = 'Y';
            try {
                a.feed(requests, 0, requests.length);
                fail("expected reply overflow");
            } catch (IllegalStateException expectedOverflow) {
                assertEquals(0, a.drainReplies().length);
            }
            frame = a.snapshot();
            text(frame, 1, 0, 'Y');
            assertEquals(2, frame[2]);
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

    private static void reply(GhosttyVt vt, String expected) {
        assertEquals(expected, new String(vt.drainReplies(), StandardCharsets.UTF_8));
    }

    public void testSessionOperations() {
        String savedTitle;
        String savedDirectory;
        try (GhosttyVt a = new GhosttyVt(10, 4, 9, 18);
             GhosttyVt b = new GhosttyVt(10, 4, 7, 13)) {
            reply(a, "");
            feed(a, "\033[?2048h");
            reply(a, "\033[48;4;10;72;90t");
            a.resize(12, 5, 11, 19);
            reply(a, "\033[48;5;12;95;132t");
            reply(b, "");
            b.resize(10, 4, 7, 15);
            reply(b, "");
            feed(b, "\033[14t");
            reply(b, "\033[4;60;70t");
            byte[] queries = new byte[682 * 4];
            for (int i = 0; i < 682; i++) {
                queries[4 * i] = 27;
                queries[4 * i + 1] = '[';
                queries[4 * i + 2] = '6';
                queries[4 * i + 3] = 'n';
            }
            a.feed(queries, 0, queries.length);
            try {
                a.resize(13, 6, 10, 20);
                fail("expected resize reply overflow");
            } catch (IllegalStateException expected) { }
            reply(a, "");
            assertEquals(13, a.snapshot()[0]);
            assertEquals(6, a.snapshot()[1]);
            feed(a, "\033[14t\033[16t\033[18t");
            reply(a, "\033[4;120;130t\033[6;20;10t\033[8;6;13t");
            a.resize(12, 5, 11, 19);
            reply(a, "\033[48;5;12;95;132t");
            feed(a, "\033]2;h\u00e9llo\ud83d\ude80\033\\\033]7;file://host/tmp\033\\X");
            savedTitle = a.title();
            savedDirectory = a.workingDirectory();
            assertEquals("h\u00e9llo\ud83d\ude80", savedTitle);
            assertEquals("file://host/tmp", savedDirectory);
            assertEquals("", b.title());
            feed(a, "\033[6n\033]2;unfinished");
            a.reset();
            reply(a, "\033[1;2R");
            feed(a, "\033[14t\033[16t");
            reply(a, "\033[4;95;132t\033[6;19;11t");
            assertEquals("", a.title());
            assertEquals("", a.workingDirectory());
            int[] frame = a.snapshot();
            assertEquals(12, frame[0]);
            assertEquals(5, frame[1]);
            assertEquals(0, frame[2]);
            assertEquals(0, frame[3]);
            text(frame, 0, 0);
            a.feed(new byte[] {(byte) 0xe4, (byte) 0xb8}, 0, 2);
            a.reset();
            feed(a, "Z");
            text(a.snapshot(), 0, 0, 'Z');
        }
        assertEquals("h\u00e9llo\ud83d\ude80", savedTitle);
        assertEquals("file://host/tmp", savedDirectory);
    }

    public void testNotificationDrainAndReset() {
        try (SessionBackend backend = GhosttySessionBackend.FACTORY.create(
            null, 10, 4, 8, 16, 10, null)) {
            String input = "\033]9;hello\007\033]777;notify;Title;Body\007" +
                "\033]99;i=a:d=1:p=body;Osc\007" +
                "\033]99;i=b:d=1:p=body;split\033";
            byte[] bytes = input.getBytes(StandardCharsets.UTF_8);
            backend.feed(bytes, bytes.length);
            List<TerminalNotification> notifications = backend.takeNotifications();
            assertEquals(3, notifications.size());
            assertEquals("hello", notifications.get(0).body);
            assertEquals("Title", notifications.get(1).title);
            assertEquals("Body", notifications.get(1).body);
            assertEquals("Osc", notifications.get(2).body);

            byte[] slash = "\\".getBytes(StandardCharsets.UTF_8);
            backend.feed(slash, slash.length);
            notifications = backend.takeNotifications();
            assertEquals(1, notifications.size());
            assertEquals("split", notifications.get(0).body);

            backend.reset();
            assertTrue(backend.takeNotificationsReset());
            assertFalse(backend.takeNotificationsReset());
            assertTrue(backend.takeNotifications().isEmpty());
        }
    }

    public void testTitleByteLimit() {
        try (GhosttyVt vt = new GhosttyVt(10, 4)) {
            StringBuilder prefix = new StringBuilder();
            for (int i = 0; i < 1023; i++) prefix.append('x');
            feed(vt, "\033]2;" + prefix + "\u00e9\033\\");
            assertEquals(prefix + "\ufffd", vt.title());
        }
    }

    public void testBoundsAndClose() {
        try {
            new GhosttyVt(0, 4);
            fail("expected invalid dimensions");
        } catch (IllegalArgumentException expected) { }
        try {
            new GhosttyVt(10, 4, 0, 16);
            fail("expected invalid pixels");
        } catch (IllegalArgumentException expected) { }
        try {
            new GhosttyVt(10, 4, Integer.MAX_VALUE, 16);
            fail("expected pixel overflow");
        } catch (IllegalArgumentException expected) { }
        GhosttyVt vt = new GhosttyVt(10, 4);
        try {
            try {
                vt.resize(10, 4, 8, 0);
                fail("expected invalid pixels");
            } catch (IllegalArgumentException expected) { }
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
        try {
            vt.reset();
            fail("expected closed instance");
        } catch (IllegalStateException expected) { }
        try {
            vt.title();
            fail("expected closed instance");
        } catch (IllegalStateException expected) { }
        try {
            vt.workingDirectory();
            fail("expected closed instance");
        } catch (IllegalStateException expected) { }
    }
}
