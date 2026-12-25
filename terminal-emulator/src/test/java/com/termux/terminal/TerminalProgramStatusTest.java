package com.termux.terminal;

import junit.framework.TestCase;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

public class TerminalProgramStatusTest extends TestCase {

    private static final class SnapshotBuilder {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final DataOutputStream out = new DataOutputStream(bytes);
        int count;

        SnapshotBuilder(int count) {
            this.count = count;
            writeInt(count);
        }

        void writeInt(int value) {
            try {
                out.writeInt(value);
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        }

        SnapshotBuilder record(int state, int kind, int progress, int idLength, int appLength,
                int titleLength, int messageLength) {
            writeInt(state);
            writeInt(kind);
            writeInt(progress);
            writeInt(idLength);
            writeInt(appLength);
            writeInt(titleLength);
            writeInt(messageLength);
            return this;
        }

        SnapshotBuilder text(String value) {
            try {
                out.write(value.getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) {
                throw new AssertionError(e);
            }
            return this;
        }

        byte[] build() {
            return bytes.toByteArray();
        }
    }

    public void testDecodesSnapshotAndSanitizesUntrustedFields() {
        SnapshotBuilder builder = new SnapshotBuilder(1);
        builder.record(1, 2, 40, 5, 8, 7, 10);
        builder.text("build");
        builder.text("cargo\u202e");
        builder.text("Build\tX");
        builder.text("working\r\n!");
        List<TerminalProgramStatus> records =
            TerminalProgramStatus.decodeSnapshot(builder.build());
        assertEquals(1, records.size());
        TerminalProgramStatus record = records.get(0);
        assertEquals("build", record.id);
        assertEquals(TerminalProgramStatus.State.WORKING, record.state);
        assertEquals(TerminalProgramStatus.Kind.NONE, record.kind);
        assertEquals(40, record.progress);
        assertEquals("cargo", record.app);
        assertEquals("Build X", record.title);
        assertEquals("working !", record.message);
    }

    public void testBlockedKindAndProgressRulesAndTruncation() {
        StringBuilder message = new StringBuilder();
        for (int i = 0; i < 3000; i++) message.append('m');
        TerminalProgramStatus blocked = new TerminalProgramStatus("id", TerminalProgramStatus.State.BLOCKED,
            TerminalProgramStatus.Kind.AUTH, 100, "app", "title", message.toString());
        assertEquals(TerminalProgramStatus.Kind.AUTH, blocked.kind);
        assertEquals(100, blocked.progress);
        assertEquals(TerminalProgramStatus.MAX_MESSAGE_CHARS, blocked.message.length());

        TerminalProgramStatus done = new TerminalProgramStatus("id", TerminalProgramStatus.State.DONE,
            TerminalProgramStatus.Kind.PERMISSION, 101, repeat('a', 40), repeat('t', 300), "m");
        assertEquals(TerminalProgramStatus.Kind.NONE, done.kind);
        assertEquals(-1, done.progress);
        assertEquals(TerminalProgramStatus.MAX_APP_CHARS, done.app.length());
        assertEquals(TerminalProgramStatus.MAX_TITLE_CHARS, done.title.length());

        TerminalProgramStatus outOfRange = new TerminalProgramStatus("", TerminalProgramStatus.State.WORKING,
            TerminalProgramStatus.Kind.NONE, -1, null, null, null);
        assertEquals(-1, outOfRange.progress);
        assertEquals("", outOfRange.app);
    }

    public void testRejectsMalformedSnapshot() {
        assertThrows(() -> TerminalProgramStatus.decodeSnapshot(null));
        assertThrows(() -> TerminalProgramStatus.decodeSnapshot(new byte[0]));
        assertThrows(() -> TerminalProgramStatus.decodeSnapshot(new SnapshotBuilder(-1).build()));
        assertThrows(() -> TerminalProgramStatus.decodeSnapshot(
            new SnapshotBuilder(TerminalProgramStatus.MAX_RECORDS + 1).build()));
        assertThrows(() -> TerminalProgramStatus.decodeSnapshot(
            new SnapshotBuilder(1).record(9, 0, -1, 0, 0, 0, 0).build()));
        assertThrows(() -> TerminalProgramStatus.decodeSnapshot(
            new SnapshotBuilder(1).record(0, 0, -1, 1, 0, 0, 0).build()));
        SnapshotBuilder trailing = new SnapshotBuilder(0);
        trailing.writeInt(1);
        assertThrows(() -> TerminalProgramStatus.decodeSnapshot(trailing.build()));
        // A field length larger than the payload is rejected.
        assertThrows(() -> TerminalProgramStatus.decodeSnapshot(
            new SnapshotBuilder(1).record(0, 0, -1, 100, 0, 0, 0).build()));
    }

    public void testEqualsAndHashCode() {
        TerminalProgramStatus first = new TerminalProgramStatus("id", TerminalProgramStatus.State.IDLE,
            TerminalProgramStatus.Kind.NONE, -1, "app", "title", "msg");
        TerminalProgramStatus second = new TerminalProgramStatus("id", TerminalProgramStatus.State.IDLE,
            TerminalProgramStatus.Kind.PERMISSION, 50, "app", "title", "msg");
        assertEquals(first, second);
        assertEquals(first.hashCode(), second.hashCode());
        assertFalse(first.equals(new TerminalProgramStatus("other", TerminalProgramStatus.State.IDLE,
            TerminalProgramStatus.Kind.NONE, -1, "app", "title", "msg")));
    }

    private static String repeat(char value, int count) {
        StringBuilder builder = new StringBuilder(count);
        for (int i = 0; i < count; i++) builder.append(value);
        return builder.toString();
    }

    private static void assertThrows(Runnable runnable) {
        try {
            runnable.run();
            fail("Expected IllegalStateException");
        } catch (IllegalStateException expected) {
            // Expected.
        }
    }

}
