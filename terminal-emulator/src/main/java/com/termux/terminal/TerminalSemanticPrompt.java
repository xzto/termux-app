package com.termux.terminal;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Bounded, sanitized OSC 133 shell integration event. */
public final class TerminalSemanticPrompt {

    public enum Kind { PROMPT_START, INPUT_START, OUTPUT_START, COMMAND_END }

    public enum PromptKind { PRIMARY, RIGHT, CONTINUATION, SECONDARY }

    /** Current command step tracked by the session. */
    public enum State { NONE, PROMPT, INPUT, OUTPUT, COMMAND_END }

    static final int MAX_COMMAND_CHARS = 2048;
    static final int MAX_ERROR_CHARS = 2048;

    public final Kind kind;
    public final PromptKind promptKind;
    public final State state;
    public final boolean hasExitCode;
    public final int exitCode;
    public final String command;
    public final String error;

    public TerminalSemanticPrompt(Kind kind, PromptKind promptKind, boolean hasExitCode, int exitCode,
            String command, String error) {
        if (kind == null) throw new IllegalArgumentException("kind == null");
        this.kind = kind;
        this.promptKind = kind == Kind.PROMPT_START && promptKind != null
            ? promptKind : PromptKind.PRIMARY;
        this.state = stateFor(kind);
        this.hasExitCode = kind == Kind.COMMAND_END && hasExitCode;
        this.exitCode = this.hasExitCode ? exitCode : 0;
        this.command = kind == Kind.OUTPUT_START
            ? truncate(sanitize(command == null ? "" : command), MAX_COMMAND_CHARS) : "";
        this.error = kind == Kind.COMMAND_END
            ? truncate(sanitize(error == null ? "" : error), MAX_ERROR_CHARS) : "";
    }

    private static State stateFor(Kind kind) {
        switch (kind) {
            case PROMPT_START: return State.PROMPT;
            case INPUT_START: return State.INPUT;
            case OUTPUT_START: return State.OUTPUT;
            case COMMAND_END: return State.COMMAND_END;
            default: throw new IllegalArgumentException("kind");
        }
    }

    /** Decodes the native event payload; returns null for unknown kinds or a malformed payload. */
    static TerminalSemanticPrompt fromBridge(byte[] payload) {
        if (payload == null || payload.length < 24) return null;
        ByteBuffer buffer = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN);
        int nativeKind = buffer.getInt();
        int nativePromptKind = buffer.getInt();
        boolean hasExitCode = buffer.getInt() != 0;
        int exitCode = buffer.getInt();
        int commandLength = buffer.getInt();
        int errorLength = buffer.getInt();
        if (commandLength < 0 || errorLength < 0 ||
            commandLength > buffer.remaining() ||
            errorLength > buffer.remaining() - commandLength) return null;
        Kind kind = kindFromBridge(nativeKind);
        if (kind == null) return null;
        PromptKind promptKind = promptKindFromBridge(nativePromptKind);
        byte[] commandBytes = new byte[commandLength];
        buffer.get(commandBytes);
        byte[] errorBytes = new byte[errorLength];
        buffer.get(errorBytes);
        if (buffer.hasRemaining()) return null;
        return new TerminalSemanticPrompt(kind, promptKind, hasExitCode, exitCode,
            new String(commandBytes, StandardCharsets.UTF_8),
            new String(errorBytes, StandardCharsets.UTF_8));
    }

    private static Kind kindFromBridge(int value) {
        switch (value) {
            case 1: return Kind.PROMPT_START;
            case 2: return Kind.INPUT_START;
            case 3: return Kind.OUTPUT_START;
            case 4: return Kind.COMMAND_END;
            default: return null;
        }
    }

    private static PromptKind promptKindFromBridge(int value) {
        switch (value) {
            case 1: return PromptKind.RIGHT;
            case 2: return PromptKind.CONTINUATION;
            case 3: return PromptKind.SECONDARY;
            default: return PromptKind.PRIMARY;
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
        if (!(other instanceof TerminalSemanticPrompt)) return false;
        TerminalSemanticPrompt event = (TerminalSemanticPrompt) other;
        return kind == event.kind && promptKind == event.promptKind &&
            hasExitCode == event.hasExitCode && exitCode == event.exitCode &&
            command.equals(event.command) && error.equals(event.error);
    }

    @Override
    public int hashCode() {
        int result = kind.hashCode();
        result = 31 * result + promptKind.hashCode();
        result = 31 * result + (hasExitCode ? 1 : 0);
        result = 31 * result + exitCode;
        result = 31 * result + command.hashCode();
        result = 31 * result + error.hashCode();
        return result;
    }

}
