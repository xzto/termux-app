package com.termux.terminal;

import java.nio.charset.StandardCharsets;

import junit.framework.TestCase;

public class TerminalKittyClipboardTest extends TestCase {

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    public void testTextMimeAndLocationClassification() {
        assertTrue(TerminalKittyClipboard.isTextMime("text/plain"));
        assertTrue(TerminalKittyClipboard.isTextMime("text/plain;charset=utf-8"));
        assertTrue(TerminalKittyClipboard.isTextMime("UTF8_STRING"));
        assertTrue(TerminalKittyClipboard.isTextMime("TEXT"));
        assertFalse(TerminalKittyClipboard.isTextMime("text/html"));
        assertFalse(TerminalKittyClipboard.isTextMime("image/png"));
        assertFalse(TerminalKittyClipboard.isTextMime(null));
        assertTrue(TerminalKittyClipboard.isImageMime("image/png"));
        assertTrue(TerminalKittyClipboard.isImageMime(" IMAGE/PNG "));
        assertFalse(TerminalKittyClipboard.isImageMime("image/jpeg"));
        assertFalse(TerminalKittyClipboard.isImageMime("image/png;x=1"));
        assertFalse(TerminalKittyClipboard.isImageMime(null));
        assertEquals("c", TerminalKittyClipboard.selectionForLocation(0));
        assertEquals("s", TerminalKittyClipboard.selectionForLocation(1));
        assertEquals("p", TerminalKittyClipboard.selectionForLocation(2));
        assertNull(TerminalKittyClipboard.selectionForLocation(3));
    }

    public void testStrictMimeAndUtf8Decoding() {
        assertEquals("text/plain", TerminalKittyClipboard.decodeMime(bytes("text/plain")));
        assertNull(TerminalKittyClipboard.decodeMime(new byte[]{(byte) 0x80}));
        assertEquals("hi", TerminalKittyClipboard.decodeUtf8Strict(bytes("hi")));
        assertNull(TerminalKittyClipboard.decodeUtf8Strict(new byte[]{(byte) 0xff}));
        byte[] oversize = new byte[GhosttyOscProtocol.MAX_CLIPBOARD_DECODED_BYTES + 1];
        assertNull(TerminalKittyClipboard.decodeUtf8Strict(oversize));
    }

    public void testWriteParsingAcceptsTextAliasesAndRejectsUnsupportedMimes() {
        TerminalKittyClipboard.ParsedWrite parsed = TerminalKittyClipboard.parseWrite("c",
            new String[]{"text/plain", "TEXT", "UTF8_STRING"},
            new byte[][]{bytes("same"), bytes("same"), bytes("same")});
        assertEquals(TerminalKittyClipboard.RESULT_SUCCESS, parsed.status);
        assertEquals(TerminalClipboardRequest.Kind.WRITE, parsed.request.kind);
        assertEquals("same", parsed.request.text);

        parsed = TerminalKittyClipboard.parseWrite("c", new String[0], new byte[0][]);
        assertEquals(TerminalKittyClipboard.RESULT_SUCCESS, parsed.status);
        assertEquals(TerminalClipboardRequest.Kind.CLEAR, parsed.request.kind);

        parsed = TerminalKittyClipboard.parseWrite("c", new String[]{"text/plain", "image/png"},
            new byte[][]{bytes("a"), bytes("b")});
        assertEquals(TerminalKittyClipboard.RESULT_UNSUPPORTED, parsed.status);

        parsed = TerminalKittyClipboard.parseWrite("c", new String[]{"text/plain", "TEXT"},
            new byte[][]{bytes("a"), bytes("b")});
        assertEquals(TerminalKittyClipboard.RESULT_INVALID_DATA, parsed.status);

        parsed = TerminalKittyClipboard.parseWrite("c", new String[]{"text/plain"},
            new byte[][]{{(byte) 0xff}});
        assertEquals(TerminalKittyClipboard.RESULT_INVALID_DATA, parsed.status);

        parsed = TerminalKittyClipboard.parseWrite("c", new String[]{"text/plain"},
            new byte[][]{bytes("a"), bytes("b")});
        assertEquals(TerminalKittyClipboard.RESULT_INVALID_DATA, parsed.status);

        parsed = TerminalKittyClipboard.parseWrite(null, new String[0], new byte[0][]);
        assertEquals(TerminalKittyClipboard.RESULT_DENIED, parsed.status);
    }

    public void testReadMimeRequests() {
        assertTrue(TerminalKittyClipboard.requestsText(new String[]{"text/plain"}));
        assertTrue(TerminalKittyClipboard.requestsText(new String[]{"image/png", "TEXT"}));
        assertFalse(TerminalKittyClipboard.requestsText(new String[]{"image/png"}));
        assertFalse(TerminalKittyClipboard.requestsText(new String[0]));
        assertTrue(TerminalKittyClipboard.requestsImage(new String[]{"image/png"}));
        assertTrue(TerminalKittyClipboard.requestsImage(new String[]{"TEXT", "image/png"}));
        assertFalse(TerminalKittyClipboard.requestsImage(new String[]{"image/jpeg"}));
        assertFalse(TerminalKittyClipboard.requestsImage(new String[0]));
    }

    public void testReadResultCarriesImageBytesAndAvailability() {
        byte[] png = new byte[]{(byte) 0x89, 'P', 'N', 'G'};
        TerminalKittyClipboard.ReadResult result = TerminalKittyClipboard.ReadResult
            .success("Hello", png, true, true, false);
        assertEquals(TerminalKittyClipboard.RESULT_SUCCESS, result.status);
        assertEquals("Hello", result.text);
        assertSame(png, result.imagePng);
        assertTrue(result.available);
        assertTrue(result.imageAvailable);
        assertFalse(result.remember);
        assertNull(TerminalKittyClipboard.ReadResult.denied().imagePng);
    }
}
