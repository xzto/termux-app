package com.termux.terminal;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * Strict MIME and payload validation for the Kitty clipboard protocol (OSC 5522).
 * Android exposes only a text clipboard, so non-text representations are refused
 * instead of being silently dropped.
 */
final class TerminalKittyClipboard {

	static final int RESULT_SUCCESS = 0;
	static final int RESULT_DENIED = 1;
	static final int RESULT_UNSUPPORTED = 2;
	static final int RESULT_BUSY = 3;
	static final int RESULT_INVALID_DATA = 4;
	static final int RESULT_IO_ERROR = 5;

	static final class ReadResult {
		final int status;
		final String text;
		final boolean available;
		final boolean remember;

		ReadResult(int status, String text, boolean available, boolean remember) {
			this.status = status;
			this.text = text;
			this.available = available;
			this.remember = remember;
		}

		static ReadResult denied() {
			return new ReadResult(RESULT_DENIED, null, false, false);
		}

		static ReadResult unsupported() {
			return new ReadResult(RESULT_UNSUPPORTED, null, false, false);
		}

		static ReadResult busy() {
			return new ReadResult(RESULT_BUSY, null, false, false);
		}

		static ReadResult success(String text, boolean available, boolean remember) {
			return new ReadResult(RESULT_SUCCESS, text, available, remember);
		}
	}

	static final class WriteResult {
		final int status;
		final boolean remember;

		WriteResult(int status, boolean remember) {
			this.status = status;
			this.remember = remember;
		}

		static WriteResult denied() {
			return new WriteResult(RESULT_DENIED, false);
		}

		static WriteResult unsupported() {
			return new WriteResult(RESULT_UNSUPPORTED, false);
		}

		static WriteResult busy() {
			return new WriteResult(RESULT_BUSY, false);
		}

		static WriteResult invalidData() {
			return new WriteResult(RESULT_INVALID_DATA, false);
		}

		static WriteResult ioError() {
			return new WriteResult(RESULT_IO_ERROR, false);
		}

		static WriteResult success(boolean remember) {
			return new WriteResult(RESULT_SUCCESS, remember);
		}
	}

	static final class ParsedWrite {
		final int status;
		final TerminalClipboardRequest request;

		ParsedWrite(int status, TerminalClipboardRequest request) {
			this.status = status;
			this.request = request;
		}
	}

	private TerminalKittyClipboard() {
	}

	static boolean isTextMime(String mime) {
		if (mime == null) return false;
		String value = mime.trim();
		if ("UTF8_STRING".equals(value) || "TEXT".equals(value) || "STRING".equals(value))
			return true;
		int semicolon = value.indexOf(';');
		String base = semicolon >= 0 ? value.substring(0, semicolon).trim() : value;
		return "text/plain".equalsIgnoreCase(base);
	}

	static String selectionForLocation(int location) {
		switch (location) {
			case 0: return "c";
			case 1: return "s";
			case 2: return "p";
			default: return null;
		}
	}

	static String decodeMime(byte[] mime) {
		if (mime == null) return null;
		for (int i = 0; i < mime.length; i++) {
			int b = mime[i] & 0xFF;
			if (b < 0x20 || b > 0x7E) return null;
		}
		return new String(mime, StandardCharsets.US_ASCII).trim();
	}

	static String decodeUtf8Strict(byte[] data) {
		if (data == null) return null;
		if (data.length > GhosttyOscProtocol.MAX_CLIPBOARD_DECODED_BYTES) return null;
		CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
			.onMalformedInput(CodingErrorAction.REPORT)
			.onUnmappableCharacter(CodingErrorAction.REPORT);
		try {
			return decoder.decode(ByteBuffer.wrap(data)).toString();
		} catch (CharacterCodingException e) {
			return null;
		}
	}

	/**
	 * Validates a Kitty write transaction. All representations must be text-like
	 * and agree on the same UTF-8 value; zero contents means clear.
	 */
	static ParsedWrite parseWrite(String selection, String[] mimes, byte[][] contents) {
		if (selection == null) return new ParsedWrite(RESULT_DENIED, null);
		int count = contents == null ? 0 : contents.length;
		if (count == 0)
			return new ParsedWrite(RESULT_SUCCESS,
				new TerminalClipboardRequest(selection, TerminalClipboardRequest.Kind.CLEAR, null));
		if (mimes == null || mimes.length != count)
			return new ParsedWrite(RESULT_INVALID_DATA, null);
		String text = null;
		for (int i = 0; i < count; i++) {
			if (!isTextMime(mimes[i]))
				return new ParsedWrite(RESULT_UNSUPPORTED, null);
			String decoded = decodeUtf8Strict(contents[i]);
			if (decoded == null)
				return new ParsedWrite(RESULT_INVALID_DATA, null);
			if (text == null) {
				text = decoded;
			} else if (!text.equals(decoded)) {
				return new ParsedWrite(RESULT_INVALID_DATA, null);
			}
		}
		return new ParsedWrite(RESULT_SUCCESS,
			new TerminalClipboardRequest(selection, TerminalClipboardRequest.Kind.WRITE, text));
	}

	static boolean requestsText(String[] mimes) {
		if (mimes == null) return false;
		for (String mime : mimes) {
			if (isTextMime(mime)) return true;
		}
		return false;
	}
}
