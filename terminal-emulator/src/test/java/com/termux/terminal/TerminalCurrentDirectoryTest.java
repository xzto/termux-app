package com.termux.terminal;

import junit.framework.TestCase;

public class TerminalCurrentDirectoryTest extends TestCase {

    public void testAcceptsStrictLocalFileUris() {
        assertEquals("/", TerminalCurrentDirectory.parseLocalFileUri("file:///"));
        assertEquals("/tmp", TerminalCurrentDirectory.parseLocalFileUri("file:///tmp"));
        assertEquals("/tmp", TerminalCurrentDirectory.parseLocalFileUri("file:///tmp/"));
        assertEquals("/data/data/com.termux/files/home",
            TerminalCurrentDirectory.parseLocalFileUri("file:///data/data/com.termux/files/home"));
        assertEquals("/tmp/my dir", TerminalCurrentDirectory.parseLocalFileUri("file:///tmp/my%20dir"));
        assertEquals("/tmp/\u00e9\ud83d\ude80",
            TerminalCurrentDirectory.parseLocalFileUri("file:///tmp/%C3%A9%F0%9F%9A%80"));
        assertEquals("/a/b", TerminalCurrentDirectory.parseLocalFileUri("file:///a%2Fb"));
    }

    public void testAcceptsStrictBareAbsolutePaths() {
        assertEquals("/", TerminalCurrentDirectory.parse("/"));
        assertEquals("/tmp", TerminalCurrentDirectory.parse("/tmp"));
        assertEquals("/tmp", TerminalCurrentDirectory.parse("/tmp/"));
        assertEquals("/home/user/project", TerminalCurrentDirectory.parse("/home/user/project"));
        assertEquals("/home/user/my project", TerminalCurrentDirectory.parse("/home/user/my project"));
        assertEquals("/tmp/a b/c d", TerminalCurrentDirectory.parse("/tmp/a b/c d"));
        assertEquals("/tmp/\u00e9", TerminalCurrentDirectory.parse("/tmp/\u00e9"));
        assertEquals("/home/user/project",
            TerminalCurrentDirectory.parse("file:///home/user/project"));
    }

    public void testNormalizesDotSegmentsWithoutFilesystemAccess() {
        assertEquals("/etc", TerminalCurrentDirectory.parseLocalFileUri("file:///a/../../etc"));
        assertEquals("/b", TerminalCurrentDirectory.parseLocalFileUri("file:///a/%2e%2e/b"));
        assertEquals("/a/b", TerminalCurrentDirectory.parseLocalFileUri("file:///a/./b"));
        assertEquals("/", TerminalCurrentDirectory.parseLocalFileUri("file:///.."));

        assertEquals("/etc", TerminalCurrentDirectory.parse("/a/../../etc"));
        assertEquals("/b", TerminalCurrentDirectory.parse("/a/../b"));
        assertEquals("/a/b", TerminalCurrentDirectory.parse("/a/./b"));
        assertEquals("/", TerminalCurrentDirectory.parse("/.."));
        assertEquals("/tmp/x", TerminalCurrentDirectory.parse("/tmp//x/."));
        // Bare paths are not percent-decoded, so %2e%2e is a literal segment.
        assertEquals("/a/%2e%2e/b", TerminalCurrentDirectory.parse("/a/%2e%2e/b"));
    }

    public void testRejectsRemoteAuthoritiesAndUserinfo() {
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file://host/tmp"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file://localhost/tmp"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file://user@host/tmp"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file://user:pass@host/tmp"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file:////host/tmp"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file:////tmp///"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("https://example.com/tmp"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file:/tmp"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file://"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("/tmp"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("tmp"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri(""));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri(null));

        assertNull(TerminalCurrentDirectory.parse("file://host/tmp"));
        assertNull(TerminalCurrentDirectory.parse("file://user@host/tmp"));
        assertNull(TerminalCurrentDirectory.parse("https://example.com/tmp"));
        assertNull(TerminalCurrentDirectory.parse("file:/tmp"));
        assertNull(TerminalCurrentDirectory.parse("//host/tmp"));
        assertNull(TerminalCurrentDirectory.parse("///tmp"));
    }

    public void testRejectsRelativeEmptyAndMalformedBarePaths() {
        assertNull(TerminalCurrentDirectory.parse(null));
        assertNull(TerminalCurrentDirectory.parse(""));
        assertNull(TerminalCurrentDirectory.parse("tmp"));
        assertNull(TerminalCurrentDirectory.parse("./tmp"));
        assertNull(TerminalCurrentDirectory.parse("../tmp"));
        assertNull(TerminalCurrentDirectory.parse("~/tmp"));
        assertNull(TerminalCurrentDirectory.parse("C:\\tmp"));
        assertNull(TerminalCurrentDirectory.parse("/tmp\\x"));
        assertNull(TerminalCurrentDirectory.parse("/tmp?x"));
        assertNull(TerminalCurrentDirectory.parse("/tmp#x"));
        assertNull(TerminalCurrentDirectory.parse("/tmp/\ud800"));
        assertNull(TerminalCurrentDirectory.parse("/tmp/\udc00"));
    }

    public void testRejectsControlsBidiAndInvalidPathCharacters() {
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file:///tmp/%00x"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file:///tmp/%0A"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file:///tmp/%1B"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file:///tmp/%7F"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file:///tmp/%C2%85"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file:///tmp/%E2%80%AE"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file:///tmp/%E2%80%8F"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file:///tmp/%E2%80%A8"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file:///tmp/%5C"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file:///tmp\\x"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file:///tmp?x"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file:///tmp#x"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file:///tmp with space"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file:///tmp/\u00e9"));

        assertNull(TerminalCurrentDirectory.parse("/tmp/\u0000"));
        assertNull(TerminalCurrentDirectory.parse("/tmp/\u0007"));
        assertNull(TerminalCurrentDirectory.parse("/tmp/\n"));
        assertNull(TerminalCurrentDirectory.parse("/tmp/\u001b"));
        assertNull(TerminalCurrentDirectory.parse("/tmp/\u007f"));
        assertNull(TerminalCurrentDirectory.parse("/tmp/\u0085"));
        assertNull(TerminalCurrentDirectory.parse("/tmp/\u202e"));
        assertNull(TerminalCurrentDirectory.parse("/tmp/\u200f"));
        assertNull(TerminalCurrentDirectory.parse("/tmp/\u2028"));
    }

    public void testRejectsMalformedPercentAndInvalidUtf8() {
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file:///tmp/%"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file:///tmp/%2"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file:///tmp/%GG"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file:///tmp/%C3%28"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file:///tmp/%FF"));
        assertNull(TerminalCurrentDirectory.parseLocalFileUri("file:///tmp/%ED%A0%80"));
    }

    public void testRejectsOversizedUriAndBarePath() {
        StringBuilder uri = new StringBuilder("file:///");
        while (uri.length() <= 4096) uri.append('a');
        assertNull(TerminalCurrentDirectory.parseLocalFileUri(uri.toString()));

        StringBuilder bare = new StringBuilder("/");
        while (bare.length() <= 4096) bare.append('a');
        assertNull(TerminalCurrentDirectory.parse(bare.toString()));
        assertEquals(4096, TerminalCurrentDirectory.parse(bare.substring(0, 4096)).length());
    }
}
