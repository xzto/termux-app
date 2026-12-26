package com.termux.terminal;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * Pure-Java security policy for OSC 8 and plain-text link URIs.
 *
 * <p>Only {@code http}, {@code https} and strict local {@code file} links are
 * accepted. Accepted URIs are bounded to {@link #MAX_URI_LENGTH}, contain no
 * control characters, bidi overrides, whitespace or malformed percent escapes,
 * and always require explicit user confirmation. Local file links must have an
 * empty or {@code localhost} authority and an absolute path without traversal
 * segments. This class never resolves, touches the filesystem, launches or
 * auto-opens a URI.</p>
 */
public final class TerminalLinkPolicy {

    /** Maximum accepted URI length in UTF-16 code units and in UTF-8 bytes. */
    public static final int MAX_URI_LENGTH = 2048;

    private static final int MAX_HOST_LENGTH = 253;
    private static final int MAX_LABEL_LENGTH = 63;

    private TerminalLinkPolicy() {
    }

    /** Why a URI was rejected. */
    public enum RejectionReason {
        EMPTY,
        TOO_LONG,
        CONTROL_CHARACTER,
        BIDI_CONTROL,
        WHITESPACE,
        INVALID_CHARACTER,
        INVALID_PERCENT_ENCODING,
        MISSING_SCHEME,
        DISALLOWED_SCHEME,
        MALFORMED_URI,
        USER_INFO,
        INVALID_HOST,
        INVALID_PORT,
        NON_LOCAL_AUTHORITY
    }

    /** Immutable validation result. */
    public static final class Result {
        private final boolean allowed;
        private final String normalizedUri;
        private final RejectionReason rejectionReason;
        private final String localFilePath;

        private Result(boolean allowed, String normalizedUri, RejectionReason rejectionReason,
                       String localFilePath) {
            this.allowed = allowed;
            this.normalizedUri = normalizedUri;
            this.rejectionReason = rejectionReason;
            this.localFilePath = localFilePath;
        }

        public boolean isAllowed() {
            return allowed;
        }

        /**
         * Returns the full normalized URI for an accepted link, or {@code null}
         * when rejected. A confirmation UI must display this value in full.
         */
        public String getNormalizedUri() {
            return normalizedUri;
        }

        /**
         * Returns the decoded absolute path for an accepted local {@code file}
         * link, or {@code null} for other links and rejected results. Callers
         * must canonicalize it and verify it against allowed filesystem roots.
         */
        public String getLocalFilePath() {
            return localFilePath;
        }

        /** Returns the rejection reason, or {@code null} when accepted. */
        public RejectionReason getRejectionReason() {
            return rejectionReason;
        }

        /**
         * Always {@code true}: accepted links require explicit user
         * confirmation and rejected links cannot be opened at all.
         */
        public boolean requiresUserConfirmation() {
            return true;
        }

        @Override
        public String toString() {
            return allowed
                ? "Result[allowed, " + normalizedUri + "]"
                : "Result[rejected, " + rejectionReason + "]";
        }
    }

    /**
     * Validates an OSC 8 URI string and returns an immutable result. Never
     * resolves host names or performs network I/O.
     */
    public static Result validate(String rawUri) {
        if (rawUri == null || rawUri.isEmpty()) {
            return rejected(RejectionReason.EMPTY);
        }
        if (rawUri.length() > MAX_URI_LENGTH) {
            return rejected(RejectionReason.TOO_LONG);
        }

        RejectionReason scanRejection = scanCharacters(rawUri);
        if (scanRejection != null) {
            return rejected(scanRejection);
        }

        int colon = rawUri.indexOf(':');
        if (colon <= 0 || !isValidSchemePrefix(rawUri, colon)) {
            return rejected(RejectionReason.MISSING_SCHEME);
        }
        String scheme = asciiLower(rawUri.substring(0, colon));
        if (!"http".equals(scheme) && !"https".equals(scheme) && !"file".equals(scheme)) {
            return rejected(RejectionReason.DISALLOWED_SCHEME);
        }
        if (!rawUri.startsWith("://", colon)) {
            return rejected(RejectionReason.MALFORMED_URI);
        }

        if (!"file".equals(scheme)) {
            RejectionReason decodedRejection = validateDecodedPercentEncoding(rawUri, colon + 1);
            if (decodedRejection != null) {
                return rejected(decodedRejection);
            }
        }

        int authorityStart = colon + 3;
        int authorityEnd = authorityStart;
        while (authorityEnd < rawUri.length()) {
            char c = rawUri.charAt(authorityEnd);
            if (c == '/' || c == '?' || c == '#') {
                break;
            }
            authorityEnd++;
        }

        String authority = rawUri.substring(authorityStart, authorityEnd);
        if ("file".equals(scheme)) {
            return validateFileUri(rawUri, authority, authorityEnd);
        }
        if (authority.isEmpty()) {
            return rejected(RejectionReason.INVALID_HOST);
        }
        if (authority.indexOf('@') >= 0) {
            return rejected(RejectionReason.USER_INFO);
        }

        String host;
        String port = null;
        boolean ipv6 = false;
        if (authority.charAt(0) == '[') {
            int close = authority.indexOf(']');
            if (close < 0) {
                return rejected(RejectionReason.INVALID_HOST);
            }
            host = authority.substring(1, close);
            if (!isValidIpv6(host)) {
                return rejected(RejectionReason.INVALID_HOST);
            }
            if (close + 1 < authority.length()) {
                if (authority.charAt(close + 1) != ':') {
                    return rejected(RejectionReason.INVALID_HOST);
                }
                port = authority.substring(close + 2);
            }
            ipv6 = true;
        } else {
            int authorityColon = authority.indexOf(':');
            if (authorityColon >= 0) {
                if (authority.indexOf(':', authorityColon + 1) >= 0) {
                    return rejected(RejectionReason.INVALID_HOST);
                }
                host = authority.substring(0, authorityColon);
                port = authority.substring(authorityColon + 1);
            } else {
                host = authority;
            }
        }

        if (port != null && !isValidPort(port)) {
            return rejected(RejectionReason.INVALID_PORT);
        }

        String normalizedHost;
        if (ipv6) {
            normalizedHost = "[" + asciiLower(host) + "]";
        } else {
            normalizedHost = normalizeHost(host);
            if (normalizedHost == null) {
                return rejected(RejectionReason.INVALID_HOST);
            }
        }

        StringBuilder normalized = new StringBuilder(rawUri.length());
        normalized.append(scheme).append("://").append(normalizedHost);
        if (port != null) {
            normalized.append(':').append(port);
        }
        normalized.append(rawUri, authorityEnd, rawUri.length());
        return new Result(true, normalized.toString(), null, null);
    }

    private static Result validateFileUri(String rawUri, String authority,
                                          int authorityEnd) {
        if (authority.indexOf('@') >= 0) {
            return rejected(RejectionReason.USER_INFO);
        }
        if (!authority.isEmpty() && !"localhost".equalsIgnoreCase(authority)) {
            return rejected(RejectionReason.NON_LOCAL_AUTHORITY);
        }

        String rawPath = rawUri.substring(authorityEnd);
        if (rawPath.isEmpty() || rawPath.charAt(0) != '/'
            || rawPath.indexOf('?') >= 0 || rawPath.indexOf('#') >= 0) {
            return rejected(RejectionReason.MALFORMED_URI);
        }

        ByteArrayOutputStream bytes = new ByteArrayOutputStream(rawPath.length());
        for (int i = 0; i < rawPath.length(); i++) {
            char c = rawPath.charAt(i);
            if (c == '%') {
                if (i + 2 >= rawPath.length()) {
                    return rejected(RejectionReason.INVALID_PERCENT_ENCODING);
                }
                int high = hexValue(rawPath.charAt(i + 1));
                int low = hexValue(rawPath.charAt(i + 2));
                if (high < 0 || low < 0) {
                    return rejected(RejectionReason.INVALID_PERCENT_ENCODING);
                }
                int value = (high << 4) | low;
                if (value == 0) {
                    return rejected(RejectionReason.CONTROL_CHARACTER);
                }
                if (value == '/' || value == '\\') {
                    return rejected(RejectionReason.INVALID_CHARACTER);
                }
                bytes.write(value);
                i += 2;
            } else {
                int codePoint = rawPath.codePointAt(i);
                byte[] encoded = new String(Character.toChars(codePoint))
                    .getBytes(StandardCharsets.UTF_8);
                bytes.write(encoded, 0, encoded.length);
                i += Character.charCount(codePoint) - 1;
            }
        }

        final String decodedPath;
        try {
            decodedPath = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
        } catch (CharacterCodingException e) {
            return rejected(RejectionReason.INVALID_CHARACTER);
        }

        if (decodedPath.length() < 2 || decodedPath.charAt(0) != '/') {
            return rejected(RejectionReason.MALFORMED_URI);
        }
        if (decodedPath.indexOf("//") >= 0) {
            return rejected(RejectionReason.MALFORMED_URI);
        }
        for (int i = 0; i < decodedPath.length(); ) {
            int codePoint = decodedPath.codePointAt(i);
            if (codePoint == 0 || codePoint <= 0x1F
                || (codePoint >= 0x7F && codePoint <= 0x9F)
                || codePoint == 0x2028 || codePoint == 0x2029) {
                return rejected(RejectionReason.CONTROL_CHARACTER);
            }
            if (isBidiControl(codePoint)) {
                return rejected(RejectionReason.BIDI_CONTROL);
            }
            if (codePoint == '\\') {
                return rejected(RejectionReason.INVALID_CHARACTER);
            }
            i += Character.charCount(codePoint);
        }
        for (String segment : decodedPath.split("/", -1)) {
            if (".".equals(segment) || "..".equals(segment)) {
                return rejected(RejectionReason.MALFORMED_URI);
            }
        }

        return new Result(true, "file://" + rawPath, null, decodedPath);
    }

    private static RejectionReason validateDecodedPercentEncoding(String rawUri, int start) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(rawUri.length() - start);
        for (int i = start; i < rawUri.length(); i++) {
            char c = rawUri.charAt(i);
            if (c == '%') {
                int high = hexValue(rawUri.charAt(i + 1));
                int low = hexValue(rawUri.charAt(i + 2));
                bytes.write((high << 4) | low);
                i += 2;
            } else {
                int codePoint = rawUri.codePointAt(i);
                byte[] encoded = new String(Character.toChars(codePoint))
                    .getBytes(StandardCharsets.UTF_8);
                bytes.write(encoded, 0, encoded.length);
                i += Character.charCount(codePoint) - 1;
            }
        }

        final String decoded;
        try {
            decoded = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
        } catch (CharacterCodingException e) {
            return RejectionReason.INVALID_CHARACTER;
        }

        for (int i = 0; i < decoded.length(); ) {
            int codePoint = decoded.codePointAt(i);
            if (codePoint == 0 || codePoint <= 0x1F
                || (codePoint >= 0x7F && codePoint <= 0x9F)
                || codePoint == 0x2028 || codePoint == 0x2029) {
                return RejectionReason.CONTROL_CHARACTER;
            }
            if (isBidiControl(codePoint)) {
                return RejectionReason.BIDI_CONTROL;
            }
            i += Character.charCount(codePoint);
        }
        return null;
    }

    private static int hexValue(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    }

    private static Result rejected(RejectionReason reason) {
        return new Result(false, null, reason, null);
    }

    private static RejectionReason scanCharacters(String rawUri) {
        int utf8Bytes = 0;
        for (int i = 0; i < rawUri.length(); i++) {
            char c = rawUri.charAt(i);
            int codePoint;
            int charCount;
            if (c >= '\uD800' && c <= '\uDBFF') {
                if (i + 1 >= rawUri.length()) {
                    return RejectionReason.INVALID_CHARACTER;
                }
                char low = rawUri.charAt(i + 1);
                if (low < '\uDC00' || low > '\uDFFF') {
                    return RejectionReason.INVALID_CHARACTER;
                }
                codePoint = Character.toCodePoint(c, low);
                charCount = 2;
            } else if (c >= '\uDC00' && c <= '\uDFFF') {
                return RejectionReason.INVALID_CHARACTER;
            } else {
                codePoint = c;
                charCount = 1;
            }

            if (codePoint <= 0x1F || (codePoint >= 0x7F && codePoint <= 0x9F)
                || codePoint == 0x2028 || codePoint == 0x2029) {
                return RejectionReason.CONTROL_CHARACTER;
            }
            if (isBidiControl(codePoint)) {
                return RejectionReason.BIDI_CONTROL;
            }
            if (Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)) {
                return RejectionReason.WHITESPACE;
            }
            if (codePoint == 0xFEFF
                || (codePoint >= 0xFDD0 && codePoint <= 0xFDEF)
                || (codePoint & 0xFFFE) == 0xFFFE) {
                return RejectionReason.INVALID_CHARACTER;
            }
            if (codePoint <= 0x7E) {
                if (codePoint == '%') {
                    if (i + 2 >= rawUri.length()
                        || !isHexDigit(rawUri.charAt(i + 1))
                        || !isHexDigit(rawUri.charAt(i + 2))) {
                        return RejectionReason.INVALID_PERCENT_ENCODING;
                    }
                } else if (!isAllowedAscii((char) codePoint)) {
                    return RejectionReason.INVALID_CHARACTER;
                }
            }

            utf8Bytes += codePoint <= 0x7F ? 1 : codePoint <= 0x7FF ? 2 : codePoint <= 0xFFFF ? 3 : 4;
            if (utf8Bytes > MAX_URI_LENGTH) {
                return RejectionReason.TOO_LONG;
            }
            i += charCount - 1;
        }
        return null;
    }

    private static boolean isBidiControl(int codePoint) {
        return codePoint == 0x061C
            || codePoint == 0x200E
            || codePoint == 0x200F
            || (codePoint >= 0x202A && codePoint <= 0x202E)
            || (codePoint >= 0x2066 && codePoint <= 0x2069);
    }

    private static boolean isAllowedAscii(char c) {
        return (c >= 'a' && c <= 'z')
            || (c >= 'A' && c <= 'Z')
            || (c >= '0' && c <= '9')
            || "-._~:/?#[]@!$&'()*+,;=".indexOf(c) >= 0;
    }

    private static boolean isValidSchemePrefix(String rawUri, int colon) {
        char first = rawUri.charAt(0);
        if (!((first >= 'a' && first <= 'z') || (first >= 'A' && first <= 'Z'))) {
            return false;
        }
        for (int i = 1; i < colon; i++) {
            char c = rawUri.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                || c == '+' || c == '-' || c == '.')) {
                return false;
            }
        }
        return true;
    }

    private static String normalizeHost(String host) {
        if (host.isEmpty() || host.length() > MAX_HOST_LENGTH) {
            return null;
        }
        boolean numericHost = true;
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (c != '.' && (c < '0' || c > '9')) {
                numericHost = false;
                break;
            }
        }
        if (numericHost) {
            return isValidIpv4(host) ? host : null;
        }

        String[] labels = host.split("\\.", -1);
        StringBuilder normalized = new StringBuilder(host.length());
        for (String label : labels) {
            if (label.isEmpty() || label.length() > MAX_LABEL_LENGTH) {
                return null;
            }
            if (label.charAt(0) == '-' || label.charAt(label.length() - 1) == '-') {
                return null;
            }
            boolean asciiOnly = true;
            for (int i = 0; i < label.length(); ) {
                char c = label.charAt(i);
                int codePoint;
                int charCount;
                if (c >= '\uD800' && c <= '\uDBFF') {
                    codePoint = Character.toCodePoint(c, label.charAt(i + 1));
                    charCount = 2;
                } else {
                    codePoint = c;
                    charCount = 1;
                }
                if (codePoint < 0x80) {
                    if (!isAsciiLetterOrDigit((char) codePoint) && codePoint != '-') {
                        return null;
                    }
                } else {
                    asciiOnly = false;
                    if (!isUnicodeHostCharacter(codePoint)) {
                        return null;
                    }
                }
                i += charCount;
            }
            String lowerLabel = asciiLower(label);
            if (lowerLabel.startsWith("xn--") && (!asciiOnly || lowerLabel.length() <= 4)) {
                return null;
            }
            if (normalized.length() > 0) {
                normalized.append('.');
            }
            normalized.append(lowerLabel);
        }
        return normalized.toString();
    }

    private static boolean isAsciiLetterOrDigit(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }

    private static boolean isUnicodeHostCharacter(int codePoint) {
        if (Character.isLetterOrDigit(codePoint)) {
            return true;
        }
        int type = Character.getType(codePoint);
        return type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK;
    }

    private static boolean isValidIpv4(String value) {
        int octets = 0;
        int start = 0;
        for (int i = 0; i <= value.length(); i++) {
            if (i == value.length() || value.charAt(i) == '.') {
                int length = i - start;
                if (length < 1 || length > 3) {
                    return false;
                }
                if (length > 1 && value.charAt(start) == '0') {
                    return false;
                }
                int octet = 0;
                for (int j = start; j < i; j++) {
                    char c = value.charAt(j);
                    if (c < '0' || c > '9') {
                        return false;
                    }
                    octet = octet * 10 + (c - '0');
                }
                if (octet > 255) {
                    return false;
                }
                octets++;
                start = i + 1;
            }
        }
        return octets == 4;
    }

    private static boolean isValidIpv6(String value) {
        if (value.isEmpty()) {
            return false;
        }
        int doubleColon = value.indexOf("::");
        if (doubleColon >= 0 && value.indexOf("::", doubleColon + 1) >= 0) {
            return false;
        }
        if (doubleColon < 0) {
            return countIpv6Groups(value, true) == 8;
        }
        int leftGroups = countIpv6Groups(value.substring(0, doubleColon), false);
        if (leftGroups < 0) {
            return false;
        }
        int rightGroups = countIpv6Groups(value.substring(doubleColon + 2), true);
        if (rightGroups < 0) {
            return false;
        }
        return leftGroups + rightGroups <= 7;
    }

    private static int countIpv6Groups(String side, boolean allowIpv4AtEnd) {
        if (side.isEmpty()) {
            return 0;
        }
        String[] tokens = side.split(":", -1);
        int groups = 0;
        for (int i = 0; i < tokens.length; i++) {
            String token = tokens[i];
            if (token.isEmpty()) {
                return -1;
            }
            if (token.indexOf('.') >= 0) {
                if (!allowIpv4AtEnd || i != tokens.length - 1 || !isValidIpv4(token)) {
                    return -1;
                }
                groups += 2;
            } else {
                if (token.length() > 4) {
                    return -1;
                }
                for (int j = 0; j < token.length(); j++) {
                    if (!isHexDigit(token.charAt(j))) {
                        return -1;
                    }
                }
                groups++;
            }
        }
        return groups;
    }

    private static boolean isHexDigit(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static boolean isValidPort(String port) {
        if (port.isEmpty() || port.length() > 5) {
            return false;
        }
        int value = 0;
        for (int i = 0; i < port.length(); i++) {
            char c = port.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
            value = value * 10 + (c - '0');
        }
        return value >= 1 && value <= 65535;
    }

    private static String asciiLower(String value) {
        char[] chars = value.toCharArray();
        for (int i = 0; i < chars.length; i++) {
            char c = chars[i];
            if (c >= 'A' && c <= 'Z') {
                chars[i] = (char) (c + ('a' - 'A'));
            }
        }
        return new String(chars);
    }

}
