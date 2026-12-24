package com.termux.terminal;

import junit.framework.TestCase;

public class TerminalLinkPolicyTest extends TestCase {

    private static TerminalLinkPolicy.Result assertAllowed(String uri, String expectedNormalized) {
        TerminalLinkPolicy.Result result = TerminalLinkPolicy.validate(uri);
        assertNotNull(result);
        assertTrue("Expected allowed: " + uri + " (" + result + ")", result.isAllowed());
        assertNull(result.getRejectionReason());
        assertEquals(expectedNormalized, result.getNormalizedUri());
        assertTrue(result.requiresUserConfirmation());
        return result;
    }

    private static void assertRejected(String uri, TerminalLinkPolicy.RejectionReason expectedReason) {
        TerminalLinkPolicy.Result result = TerminalLinkPolicy.validate(uri);
        assertNotNull(result);
        assertFalse("Expected rejected: " + uri + " (" + result + ")", result.isAllowed());
        assertNull(result.getNormalizedUri());
        assertEquals("Unexpected rejection reason for: " + uri, expectedReason, result.getRejectionReason());
        assertTrue(result.requiresUserConfirmation());
    }

    private static String repeat(char c, int count) {
        char[] chars = new char[count];
        for (int i = 0; i < count; i++) {
            chars[i] = c;
        }
        return new String(chars);
    }

    public void testValidHttpAndHttpsWithNormalization() {
        assertAllowed("https://example.com/path?query=1#frag", "https://example.com/path?query=1#frag");
        assertAllowed("http://example.com/", "http://example.com/");
        assertAllowed("HTTPS://EXAMPLE.COM", "https://example.com");
        assertAllowed("HtTpS://ExAmPlE.CoM:443/KeepCase?Key=Value#Frag", "https://example.com:443/KeepCase?Key=Value#Frag");
        assertAllowed("http://example.com:8080/a/b", "http://example.com:8080/a/b");
        assertAllowed("https://example.com?x=1", "https://example.com?x=1");
        assertAllowed("https://example.com#frag", "https://example.com#frag");
        assertAllowed("https://example.com/path@v1?list[]=1#f@g", "https://example.com/path@v1?list[]=1#f@g");
        assertAllowed("https://example.com/100%25?q=%2F#%C3%A9", "https://example.com/100%25?q=%2F#%C3%A9");
    }

    private static void assertAllowedFile(String uri, String expectedNormalized, String expectedPath) {
        TerminalLinkPolicy.Result result = TerminalLinkPolicy.validate(uri);
        assertNotNull(result);
        assertTrue("Expected allowed: " + uri + " (" + result + ")", result.isAllowed());
        assertNull(result.getRejectionReason());
        assertEquals(expectedNormalized, result.getNormalizedUri());
        assertEquals(expectedPath, result.getLocalFilePath());
        assertTrue(result.requiresUserConfirmation());
    }

    public void testEmptyAndNullRejected() {
        assertRejected(null, TerminalLinkPolicy.RejectionReason.EMPTY);
        assertRejected("", TerminalLinkPolicy.RejectionReason.EMPTY);
    }

    public void testDangerousSchemesRejected() {
        String[] dangerous = {
            "content://com.example.data/items/1",
            "javascript:alert(1)",
            "JavaScript:alert(1)",
            "data:text/html;base64,PHNjcmlwdD4=",
            "intent://scan/#Intent;scheme=zxing;end",
            "ftp://example.com/file",
            "mailto:user@example.com",
            "tel:+123456",
            "ssh://example.com",
            "vbscript:msgbox(1)",
            "blob:https://example.com/id",
            "about:blank",
            "chrome://settings",
            "market://details?id=x",
        };
        for (String uri : dangerous) {
            assertRejected(uri, TerminalLinkPolicy.RejectionReason.DISALLOWED_SCHEME);
        }
    }

    public void testMissingSchemeAndMalformedHttpRejected() {
        String[] missingScheme = {
            "//example.com/path",
            "example.com/path",
            "/relative/path",
            "?query=1",
            "#fragment",
            "1http://example.com",
            ":foo",
            "foo/bar:baz",
        };
        for (String uri : missingScheme) {
            assertRejected(uri, TerminalLinkPolicy.RejectionReason.MISSING_SCHEME);
        }

        assertRejected("http:/example.com", TerminalLinkPolicy.RejectionReason.MALFORMED_URI);
        assertRejected("https:example.com", TerminalLinkPolicy.RejectionReason.MALFORMED_URI);
        assertRejected("http:example.com", TerminalLinkPolicy.RejectionReason.MALFORMED_URI);
    }

    public void testUserInfoRejectedButAtAllowedInPath() {
        assertRejected("https://user:pass@example.com/", TerminalLinkPolicy.RejectionReason.USER_INFO);
        assertRejected("https://user@example.com/", TerminalLinkPolicy.RejectionReason.USER_INFO);
        assertRejected("https://example.com@evil.com/", TerminalLinkPolicy.RejectionReason.USER_INFO);
        assertRejected("https://@example.com/", TerminalLinkPolicy.RejectionReason.USER_INFO);
        assertAllowed("https://example.com/user@example.com", "https://example.com/user@example.com");
    }

    public void testControlCharactersRejected() {
        int[] controls = {
            0x00, 0x01, 0x07, 0x09, 0x0A, 0x0D, 0x1B, 0x1F,
            0x7F, 0x80, 0x85, 0x9F, 0x2028, 0x2029,
        };
        for (int codePoint : controls) {
            String uri = "https://example.com/a" + new String(Character.toChars(codePoint)) + "b";
            assertRejected(uri, TerminalLinkPolicy.RejectionReason.CONTROL_CHARACTER);
        }
    }

    public void testWhitespaceRejected() {
        int[] whitespace = {0x20, 0xA0, 0x1680, 0x2003, 0x202F, 0x205F, 0x3000};
        for (int codePoint : whitespace) {
            String uri = "https://example.com/a" + new String(Character.toChars(codePoint)) + "b";
            assertRejected(uri, TerminalLinkPolicy.RejectionReason.WHITESPACE);
        }
        assertRejected(" https://example.com/", TerminalLinkPolicy.RejectionReason.WHITESPACE);
        assertRejected("https://example.com/ ", TerminalLinkPolicy.RejectionReason.WHITESPACE);
    }

    public void testBidiControlsRejected() {
        int[] bidi = {
            0x061C, 0x200E, 0x200F,
            0x202A, 0x202B, 0x202C, 0x202D, 0x202E,
            0x2066, 0x2067, 0x2068, 0x2069,
        };
        for (int codePoint : bidi) {
            String uri = "https://example.com/" + new String(Character.toChars(codePoint)) + "evil";
            assertRejected(uri, TerminalLinkPolicy.RejectionReason.BIDI_CONTROL);
        }
    }

    public void testInvalidRawCharactersRejected() {
        char[] invalid = {'\\', '"', '<', '>', '{', '}', '|', '^', '`'};
        for (char c : invalid) {
            assertRejected("https://example.com/a" + c + "b", TerminalLinkPolicy.RejectionReason.INVALID_CHARACTER);
        }
        assertRejected("https://example.com/\uD800", TerminalLinkPolicy.RejectionReason.INVALID_CHARACTER);
        assertRejected("https://example.com/\uDC00", TerminalLinkPolicy.RejectionReason.INVALID_CHARACTER);
        assertRejected("https://example.com/\uFEFF", TerminalLinkPolicy.RejectionReason.INVALID_CHARACTER);
        assertRejected("https://example.com/\uFDD0", TerminalLinkPolicy.RejectionReason.INVALID_CHARACTER);
        assertRejected("https://example.com/\uFFFF", TerminalLinkPolicy.RejectionReason.INVALID_CHARACTER);
    }

    public void testPercentEncodingValidation() {
        String[] invalid = {
            "https://example.com/%",
            "https://example.com/%2",
            "https://example.com/%ZZ",
            "https://example.com/%2G",
            "https://example.com/%G2",
        };
        for (String uri : invalid) {
            assertRejected(uri, TerminalLinkPolicy.RejectionReason.INVALID_PERCENT_ENCODING);
        }
        assertAllowed("https://example.com/%20%2f%2F%c3%a9", "https://example.com/%20%2f%2F%c3%a9");
        assertRejected("https://exa%6Dple.com/", TerminalLinkPolicy.RejectionReason.INVALID_HOST);
    }

    public void testDecodedPercentControlsBidiAndNulRejectedForHttpAndFile() {
        String[] schemes = {"http://example.com/", "https://example.com/"};
        String[] encodedControls = {"%00", "%09", "%0A", "%0D", "%1B", "%7F", "%C2%85", "%E2%80%A8"};
        for (String scheme : schemes) {
            for (String encoded : encodedControls) {
                assertRejected(scheme + "a" + encoded + "b",
                    TerminalLinkPolicy.RejectionReason.CONTROL_CHARACTER);
            }
            String[] encodedBidi = {"%E2%80%AE", "%E2%80%8F", "%E2%81%A6"};
            for (String encoded : encodedBidi) {
                assertRejected(scheme + "a" + encoded + "b",
                    TerminalLinkPolicy.RejectionReason.BIDI_CONTROL);
            }
            assertRejected(scheme + "a%FFb", TerminalLinkPolicy.RejectionReason.INVALID_CHARACTER);
            assertRejected(scheme + "a%C3b", TerminalLinkPolicy.RejectionReason.INVALID_CHARACTER);
            assertAllowed(scheme + "a%20b%2Fc", scheme + "a%20b%2Fc");
        }
        assertRejected("file:///etc/a%C2%85b", TerminalLinkPolicy.RejectionReason.CONTROL_CHARACTER);
        assertRejected("file:///etc/a%E2%80%8Fb", TerminalLinkPolicy.RejectionReason.BIDI_CONTROL);
    }

    public void testLengthBoundsInCodeUnitsAndUtf8Bytes() {
        String prefix = "https://example.com/";
        int remaining = TerminalLinkPolicy.MAX_URI_LENGTH - prefix.length();

        String exactAscii = prefix + repeat('a', remaining);
        assertEquals(TerminalLinkPolicy.MAX_URI_LENGTH, exactAscii.length());
        assertAllowed(exactAscii, exactAscii);

        assertRejected(prefix + repeat('a', remaining + 1), TerminalLinkPolicy.RejectionReason.TOO_LONG);
        assertRejected(prefix + repeat('a', 100000), TerminalLinkPolicy.RejectionReason.TOO_LONG);

        int multibyteRemaining = (TerminalLinkPolicy.MAX_URI_LENGTH - prefix.length()) / 2;
        String exactBytes = prefix + repeat('\u00E9', multibyteRemaining);
        assertEquals(TerminalLinkPolicy.MAX_URI_LENGTH, exactBytes.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        assertTrue(exactBytes.length() < TerminalLinkPolicy.MAX_URI_LENGTH);
        assertAllowed(exactBytes, exactBytes);

        assertRejected(prefix + repeat('\u00E9', multibyteRemaining) + "a", TerminalLinkPolicy.RejectionReason.TOO_LONG);
        assertRejected(prefix + repeat('\u00E9', multibyteRemaining + 1), TerminalLinkPolicy.RejectionReason.TOO_LONG);
    }

    public void testNonAsciiAllowedWithBidiAndControlsRejected() {
        assertAllowed("https://example.com/caf\u00E9/\u65E5\u672C\u8A9E/\uD83D\uDE00",
            "https://example.com/caf\u00E9/\u65E5\u672C\u8A9E/\uD83D\uDE00");
        assertAllowed("https://example.com/\u00E9?q=\u00F1#\u00FC",
            "https://example.com/\u00E9?q=\u00F1#\u00FC");
        assertAllowed("https://caf\u00E9.example/\u8DEF\u5F84", "https://caf\u00E9.example/\u8DEF\u5F84");
        assertAllowed("https://\u4F8B\u3048.\u30C6\u30B9\u30C8/", "https://\u4F8B\u3048.\u30C6\u30B9\u30C8/");
        assertAllowed("https://e\u0301xample.com/", "https://e\u0301xample.com/");

        assertRejected("https://example.com/\u00E9\u202E\u00E9", TerminalLinkPolicy.RejectionReason.BIDI_CONTROL);
        assertRejected("https://example.com/\u00E9\u0000\u00E9", TerminalLinkPolicy.RejectionReason.CONTROL_CHARACTER);
        assertRejected("https://example.com/\u00E9\u00A0\u00E9", TerminalLinkPolicy.RejectionReason.WHITESPACE);
        assertRejected("https://example.com/\u65E5\u2028\u672C", TerminalLinkPolicy.RejectionReason.CONTROL_CHARACTER);
    }

    public void testPunycodeHosts() {
        assertAllowed("https://xn--bcher-kva.example/", "https://xn--bcher-kva.example/");
        assertAllowed("HTTPS://XN--BCHER-KVA.EXAMPLE/", "https://xn--bcher-kva.example/");
        assertRejected("https://xn--/", TerminalLinkPolicy.RejectionReason.INVALID_HOST);
        assertRejected("https://xn--\u00FC.example/", TerminalLinkPolicy.RejectionReason.INVALID_HOST);
        assertRejected("https://xn--a-.example/", TerminalLinkPolicy.RejectionReason.INVALID_HOST);
        assertRejected("https://xn--bad_label.example/", TerminalLinkPolicy.RejectionReason.INVALID_HOST);
    }

    public void testHostValidation() {
        assertAllowed("https://localhost/", "https://localhost/");
        assertAllowed("https://sub.example.com/", "https://sub.example.com/");
        assertAllowed("https://127.0.0.1/", "https://127.0.0.1/");
        assertAllowed("https://0.0.0.0/", "https://0.0.0.0/");

        assertRejected("https:///path", TerminalLinkPolicy.RejectionReason.INVALID_HOST);
        assertRejected("https://", TerminalLinkPolicy.RejectionReason.INVALID_HOST);
        assertRejected("https://example..com/", TerminalLinkPolicy.RejectionReason.INVALID_HOST);
        assertRejected("https://.example.com/", TerminalLinkPolicy.RejectionReason.INVALID_HOST);
        assertRejected("https://example.com./", TerminalLinkPolicy.RejectionReason.INVALID_HOST);
        assertRejected("https://-example.com/", TerminalLinkPolicy.RejectionReason.INVALID_HOST);
        assertRejected("https://example-.com/", TerminalLinkPolicy.RejectionReason.INVALID_HOST);
        assertRejected("https://exa_mple.com/", TerminalLinkPolicy.RejectionReason.INVALID_HOST);
        assertRejected("https://999.1.1.1/", TerminalLinkPolicy.RejectionReason.INVALID_HOST);
        assertRejected("https://1.2.3/", TerminalLinkPolicy.RejectionReason.INVALID_HOST);
        assertRejected("https://127.0.0.1.5/", TerminalLinkPolicy.RejectionReason.INVALID_HOST);
        assertRejected("https://01.2.3.4/", TerminalLinkPolicy.RejectionReason.INVALID_HOST);
        assertRejected("https://123/", TerminalLinkPolicy.RejectionReason.INVALID_HOST);
        assertRejected("https://\uD83D\uDE00.example/", TerminalLinkPolicy.RejectionReason.INVALID_HOST);
        assertRejected("https://exa\u200Bmple.com/", TerminalLinkPolicy.RejectionReason.INVALID_HOST);

        String label63 = repeat('a', 63);
        assertAllowed("https://" + label63 + ".example/", "https://" + label63 + ".example/");
        assertRejected("https://" + repeat('a', 64) + ".example/", TerminalLinkPolicy.RejectionReason.INVALID_HOST);

        String host253 = label63 + "." + label63 + "." + label63 + "." + repeat('a', 61);
        assertEquals(253, host253.length());
        assertAllowed("https://" + host253 + "/", "https://" + host253 + "/");
        assertRejected("https://" + label63 + "." + label63 + "." + label63 + "." + repeat('a', 62) + "/",
            TerminalLinkPolicy.RejectionReason.INVALID_HOST);
    }

    public void testPortValidation() {
        assertAllowed("https://example.com:1/", "https://example.com:1/");
        assertAllowed("https://example.com:443/", "https://example.com:443/");
        assertAllowed("https://example.com:65535/path", "https://example.com:65535/path");

        assertRejected("https://example.com:0/", TerminalLinkPolicy.RejectionReason.INVALID_PORT);
        assertRejected("https://example.com:65536/", TerminalLinkPolicy.RejectionReason.INVALID_PORT);
        assertRejected("https://example.com:99999/", TerminalLinkPolicy.RejectionReason.INVALID_PORT);
        assertRejected("https://example.com:/", TerminalLinkPolicy.RejectionReason.INVALID_PORT);
        assertRejected("https://example.com:abc/", TerminalLinkPolicy.RejectionReason.INVALID_PORT);
        assertRejected("https://example.com:-1/", TerminalLinkPolicy.RejectionReason.INVALID_PORT);
        assertRejected("https://example.com:000000/", TerminalLinkPolicy.RejectionReason.INVALID_PORT);
        assertRejected("https://example.com:80:90/", TerminalLinkPolicy.RejectionReason.INVALID_HOST);
    }

    public void testIpv6Hosts() {
        assertAllowed("https://[::1]/", "https://[::1]/");
        assertAllowed("https://[2001:DB8::1]:8443/path", "https://[2001:db8::1]:8443/path");
        assertAllowed("https://[::ffff:192.0.2.1]/", "https://[::ffff:192.0.2.1]/");
        assertAllowed("https://[1:2:3:4:5:6:192.0.2.1]/", "https://[1:2:3:4:5:6:192.0.2.1]/");

        assertRejected("https://[::1/", TerminalLinkPolicy.RejectionReason.INVALID_HOST);
        assertRejected("https://[:::]/", TerminalLinkPolicy.RejectionReason.INVALID_HOST);
        assertRejected("https://[1:2:3:4:5:6:7:8:9]/", TerminalLinkPolicy.RejectionReason.INVALID_HOST);
        assertRejected("https://[zz::1]/", TerminalLinkPolicy.RejectionReason.INVALID_HOST);
        assertRejected("https://[1::2::3]/", TerminalLinkPolicy.RejectionReason.INVALID_HOST);
        assertRejected("https://[::1]extra/", TerminalLinkPolicy.RejectionReason.INVALID_HOST);
        assertRejected("https://[::1]:0/", TerminalLinkPolicy.RejectionReason.INVALID_PORT);
        assertRejected("https://2001:db8::1/", TerminalLinkPolicy.RejectionReason.INVALID_HOST);
    }

    public void testValidLocalFileUris() {
        String path = "/data/data/com.termux/files/home/readme.txt";
        assertAllowedFile("file://" + path, "file://" + path, path);
        assertAllowedFile("FILE://LOCALHOST" + path, "file://" + path, path);
        assertAllowedFile("file://localhost/" + path.substring(1), "file://" + path, path);
        assertAllowedFile("file:///data/data/com.termux/files/home/a%20b%23c%3Fd%25e",
            "file:///data/data/com.termux/files/home/a%20b%23c%3Fd%25e",
            "/data/data/com.termux/files/home/a b#c?d%e");
        assertAllowedFile("file:///data/data/com.termux/files/home/%E6%97%A5%E6%9C%AC",
            "file:///data/data/com.termux/files/home/%E6%97%A5%E6%9C%AC",
            "/data/data/com.termux/files/home/\u65E5\u672C");
        assertAllowedFile("file:///data/data/com.termux/files/home",
            "file:///data/data/com.termux/files/home", "/data/data/com.termux/files/home");
        assertAllowedFile("file:///data/data/com.termux/files/home/",
            "file:///data/data/com.termux/files/home/", "/data/data/com.termux/files/home/");
    }

    public void testFileAuthorityAndShapeRejected() {
        assertRejected("file://example.com/etc/passwd", TerminalLinkPolicy.RejectionReason.NON_LOCAL_AUTHORITY);
        assertRejected("file://192.168.1.1/etc/passwd", TerminalLinkPolicy.RejectionReason.NON_LOCAL_AUTHORITY);
        assertRejected("file://localhost.evil/etc/passwd", TerminalLinkPolicy.RejectionReason.NON_LOCAL_AUTHORITY);
        assertRejected("file://localhost:80/etc/passwd", TerminalLinkPolicy.RejectionReason.NON_LOCAL_AUTHORITY);
        assertRejected("file://user@localhost/etc/passwd", TerminalLinkPolicy.RejectionReason.USER_INFO);
        assertRejected("file://user@example.com/etc/passwd", TerminalLinkPolicy.RejectionReason.USER_INFO);
        assertRejected("file:/etc/passwd", TerminalLinkPolicy.RejectionReason.MALFORMED_URI);
        assertRejected("file:relative/path", TerminalLinkPolicy.RejectionReason.MALFORMED_URI);
        assertRejected("file://", TerminalLinkPolicy.RejectionReason.MALFORMED_URI);
        assertRejected("file:///", TerminalLinkPolicy.RejectionReason.MALFORMED_URI);
        assertRejected("file:///?query=1", TerminalLinkPolicy.RejectionReason.MALFORMED_URI);
        assertRejected("file:///#fragment", TerminalLinkPolicy.RejectionReason.MALFORMED_URI);
        assertRejected("file:///etc/passwd?query=1", TerminalLinkPolicy.RejectionReason.MALFORMED_URI);
        assertRejected("file:///etc/passwd#frag", TerminalLinkPolicy.RejectionReason.MALFORMED_URI);
        assertRejected("file:///etc//passwd", TerminalLinkPolicy.RejectionReason.MALFORMED_URI);
    }

    public void testFileTraversalEncodingBidiAndNulRejected() {
        assertRejected("file:///etc/../passwd", TerminalLinkPolicy.RejectionReason.MALFORMED_URI);
        assertRejected("file:///etc/./passwd", TerminalLinkPolicy.RejectionReason.MALFORMED_URI);
        assertRejected("file:///etc/%2e%2e/passwd", TerminalLinkPolicy.RejectionReason.MALFORMED_URI);
        assertRejected("file:///etc/%2E%2E/passwd", TerminalLinkPolicy.RejectionReason.MALFORMED_URI);
        assertRejected("file:///etc/a%2Fb", TerminalLinkPolicy.RejectionReason.INVALID_CHARACTER);
        assertRejected("file:///etc/a%5Cb", TerminalLinkPolicy.RejectionReason.INVALID_CHARACTER);
        assertRejected("file:///etc/%ZZ", TerminalLinkPolicy.RejectionReason.INVALID_PERCENT_ENCODING);
        assertRejected("file:///etc/%2", TerminalLinkPolicy.RejectionReason.INVALID_PERCENT_ENCODING);
        assertRejected("file:///etc/a%00b", TerminalLinkPolicy.RejectionReason.CONTROL_CHARACTER);
        assertRejected("file:///etc/a%0Ab", TerminalLinkPolicy.RejectionReason.CONTROL_CHARACTER);
        assertRejected("file:///etc/a%FFb", TerminalLinkPolicy.RejectionReason.INVALID_CHARACTER);
        assertRejected("file:///etc/a\u202Eb", TerminalLinkPolicy.RejectionReason.BIDI_CONTROL);
        assertRejected("file:///etc/a%E2%80%AEb", TerminalLinkPolicy.RejectionReason.BIDI_CONTROL);
        assertRejected("file:///etc/a\u0000b", TerminalLinkPolicy.RejectionReason.CONTROL_CHARACTER);
        assertRejected("file:///etc/a\\b", TerminalLinkPolicy.RejectionReason.INVALID_CHARACTER);
        assertRejected("file:///etc/a b", TerminalLinkPolicy.RejectionReason.WHITESPACE);
    }

}
