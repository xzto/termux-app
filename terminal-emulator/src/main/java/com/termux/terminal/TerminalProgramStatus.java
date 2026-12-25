package com.termux.terminal;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Bounded, sanitized OSC 7501 program status record. */
public final class TerminalProgramStatus {

    public enum State { IDLE, WORKING, DONE, BLOCKED, ERROR }

    public enum Kind { NONE, PERMISSION, QUESTION, AUTH }

    public static final int MAX_RECORDS = 256;
    static final int MAX_ID_CHARS = 128;
    static final int MAX_APP_CHARS = 32;
    static final int MAX_TITLE_CHARS = 192;
    static final int MAX_MESSAGE_CHARS = 2048;

    public final String id;
    public final State state;
    public final Kind kind;
    /** Percentage 0..100, or -1 when none applies. */
    public final int progress;
    public final String app;
    public final String title;
    public final String message;

    public TerminalProgramStatus(String id, State state, Kind kind, int progress, String app,
            String title, String message) {
        if (state == null) throw new IllegalArgumentException("state == null");
        this.id = truncate(sanitize(id == null ? "" : id), MAX_ID_CHARS);
        this.state = state;
        this.kind = state == State.BLOCKED && kind != null ? kind : Kind.NONE;
        this.progress = (state == State.WORKING || state == State.BLOCKED) &&
            progress >= 0 && progress <= 100 ? progress : -1;
        this.app = truncate(sanitize(app == null ? "" : app), MAX_APP_CHARS);
        this.title = truncate(sanitize(title == null ? "" : title), MAX_TITLE_CHARS);
        this.message = truncate(sanitize(message == null ? "" : message), MAX_MESSAGE_CHARS);
    }

    /** Decodes the native snapshot; malformed payloads fail instead of exposing partial state. */
    static List<TerminalProgramStatus> decodeSnapshot(byte[] snapshot) {
        if (snapshot == null || snapshot.length < 4)
            throw new IllegalStateException("Invalid program status snapshot");
        ByteBuffer buffer = ByteBuffer.wrap(snapshot).order(ByteOrder.BIG_ENDIAN);
        int count = buffer.getInt();
        if (count < 0 || count > MAX_RECORDS)
            throw new IllegalStateException("Invalid program status record count");
        ArrayList<TerminalProgramStatus> records = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            if (buffer.remaining() < 28)
                throw new IllegalStateException("Truncated program status snapshot");
            int stateValue = buffer.getInt();
            int kindValue = buffer.getInt();
            int progress = buffer.getInt();
            int idLength = buffer.getInt();
            int appLength = buffer.getInt();
            int titleLength = buffer.getInt();
            int messageLength = buffer.getInt();
            if (!validLengths(buffer, idLength, appLength, titleLength, messageLength))
                throw new IllegalStateException("Invalid program status field length");
            State state = stateFromBridge(stateValue);
            if (state == null) throw new IllegalStateException("Invalid program status state");
            String id = readString(buffer, idLength);
            String app = readString(buffer, appLength);
            String title = readString(buffer, titleLength);
            String message = readString(buffer, messageLength);
            records.add(new TerminalProgramStatus(id, state, kindFromBridge(kindValue), progress,
                app, title, message));
        }
        if (buffer.hasRemaining())
            throw new IllegalStateException("Trailing program status snapshot bytes");
        return Collections.unmodifiableList(records);
    }

    private static boolean validLengths(ByteBuffer buffer, int... lengths) {
        long total = 0;
        for (int length : lengths) {
            if (length < 0) return false;
            total += length;
        }
        return total <= buffer.remaining();
    }

    private static String readString(ByteBuffer buffer, int length) {
        byte[] bytes = new byte[length];
        buffer.get(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static State stateFromBridge(int value) {
        switch (value) {
            case 0: return State.IDLE;
            case 1: return State.WORKING;
            case 2: return State.DONE;
            case 3: return State.BLOCKED;
            case 4: return State.ERROR;
            default: return null;
        }
    }

    private static Kind kindFromBridge(int value) {
        switch (value) {
            case 1: return Kind.PERMISSION;
            case 2: return Kind.QUESTION;
            case 3: return Kind.AUTH;
            default: return Kind.NONE;
        }
    }

    private static String sanitize(String value) {
        return GhosttyOscProtocol.sanitizeText(value, true);
    }

    private static String truncate(String value, int maxChars) {
        if (value.length() <= maxChars) return value;
        int end = maxChars;
        if (end > 0 && Character.isHighSurrogate(value.charAt(end - 1))) end--;
        return value.substring(0, end);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof TerminalProgramStatus)) return false;
        TerminalProgramStatus status = (TerminalProgramStatus) other;
        return state == status.state && kind == status.kind && progress == status.progress &&
            id.equals(status.id) && app.equals(status.app) &&
            title.equals(status.title) && message.equals(status.message);
    }

    @Override
    public int hashCode() {
        int result = id.hashCode();
        result = 31 * result + state.hashCode();
        result = 31 * result + kind.hashCode();
        result = 31 * result + progress;
        result = 31 * result + app.hashCode();
        result = 31 * result + title.hashCode();
        result = 31 * result + message.hashCode();
        return result;
    }

}
