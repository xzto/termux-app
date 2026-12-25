package com.termux.terminal;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

/** Strict decoder for OSC 7 / OSC 1337 CurrentDir. Never touches the filesystem. */
final class TerminalCurrentDirectory {
    private static final int MAX_PAYLOAD_LENGTH = 4096;

    private TerminalCurrentDirectory() { }

    /**
     * Decode a raw OSC 7 / OSC 1337 CurrentDir payload. Accepts a strict local
     * {@code file:///} URI or a strict bare absolute path. Returns null for relative
     * paths, remote authorities, userinfo, control/C1/NUL/DEL/bidi characters,
     * backslashes, query/fragment delimiters, malformed percent escapes or invalid
     * UTF-8, or ambiguous paths.
     */
    static String parse(String payload) {
        if (payload == null || payload.isEmpty() || payload.length() > MAX_PAYLOAD_LENGTH) return null;
        if (payload.startsWith("file:")) return parseLocalFileUri(payload);
        return parseBarePath(payload);
    }

    /**
     * Decode a strict local {@code file:///} URI into a normalized absolute path.
     * Returns null for remote authorities, userinfo, control or bidi characters,
     * malformed percent escapes, invalid UTF-8, or ambiguous paths.
     */
    static String parseLocalFileUri(String uri) {
        if (uri == null || uri.length() < 8 || uri.length() > MAX_PAYLOAD_LENGTH) return null;
        if (!uri.startsWith("file:///")) return null;
        String rawPath = uri.substring(7);
        // A second leading slash would be an empty authority / UNC-like path.
        if (rawPath.length() > 1 && rawPath.charAt(1) == '/') return null;

        byte[] bytes = new byte[rawPath.length()];
        int byteCount = 0;
        for (int i = 0; i < rawPath.length(); i++) {
            char c = rawPath.charAt(i);
            if (c == '%') {
                if (i + 2 >= rawPath.length()) return null;
                int high = hexValue(rawPath.charAt(i + 1));
                int low = hexValue(rawPath.charAt(i + 2));
                if (high < 0 || low < 0) return null;
                bytes[byteCount++] = (byte) ((high << 4) | low);
                i += 2;
            } else {
                // Strict URI path: printable ASCII only; spaces and non-ASCII are percent-encoded.
                if (c <= 0x20 || c >= 0x7F) return null;
                if (c == '?' || c == '#') return null;
                bytes[byteCount++] = (byte) c;
            }
        }

        String decoded;
        try {
            CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
            decoded = decoder.decode(ByteBuffer.wrap(bytes, 0, byteCount)).toString();
        } catch (CharacterCodingException failure) {
            return null;
        }
        return validateAbsolutePath(decoded);
    }

    private static String parseBarePath(String path) {
        if (path.charAt(0) != '/') return null;
        // A second leading slash would be an empty authority / UNC-like path.
        if (path.length() > 1 && path.charAt(1) == '/') return null;
        return validateAbsolutePath(path);
    }

    private static String validateAbsolutePath(String path) {
        if (!path.startsWith("/")) return null;
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c < 0x20 || (c >= 0x7F && c <= 0x9F)) return null;
            if (c == '\u2028' || c == '\u2029') return null;
            if (c == '?' || c == '#') return null;
            if (c == '\\') return null;
            if (isBidiControl(c)) return null;
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= path.length() || !Character.isLowSurrogate(path.charAt(i + 1))) return null;
                i++;
            } else if (Character.isLowSurrogate(c)) {
                return null;
            }
        }
        return normalize(path);
    }

    private static String normalize(String path) {
        ArrayList<String> segments = new ArrayList<>();
        int start = 0;
        for (int i = 0; i <= path.length(); i++) {
            if (i == path.length() || path.charAt(i) == '/') {
                String segment = path.substring(start, i);
                if (!segment.isEmpty() && !".".equals(segment)) {
                    if ("..".equals(segment)) {
                        if (!segments.isEmpty()) segments.remove(segments.size() - 1);
                    } else {
                        segments.add(segment);
                    }
                }
                start = i + 1;
            }
        }
        if (segments.isEmpty()) return "/";
        StringBuilder normalized = new StringBuilder(path.length());
        for (String segment : segments) normalized.append('/').append(segment);
        return normalized.length() <= MAX_PAYLOAD_LENGTH ? normalized.toString() : null;
    }

    private static boolean isBidiControl(char c) {
        return c == '\u061C' || c == '\u200E' || c == '\u200F'
            || (c >= '\u202A' && c <= '\u202E')
            || (c >= '\u2066' && c <= '\u2069');
    }

    private static int hexValue(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    }
}
