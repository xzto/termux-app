package com.termux.terminal;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

/**
 * Strict, bounded parsers for raw OSC 99 (Kitty notification) and OSC 52 (clipboard) content.
 * Input is the content between the OSC introducer and terminator, e.g. "99;d=1;p=body;Hi".
 */
final class GhosttyOscProtocol {

	enum Terminator { BEL, ST }

	enum ParseStatus { OK, IGNORED, MALFORMED, OVERSIZE }

	enum PayloadType { TITLE, BODY }

	static final int MAX_NOTIFICATION_METADATA_BYTES = 256;
	static final int MAX_NOTIFICATION_ID_BYTES = 64;
	static final int MAX_NOTIFICATION_PLAIN_PAYLOAD_BYTES = 2048;
	static final int MAX_NOTIFICATION_ENCODED_PAYLOAD_BYTES = 4096;
	static final int MAX_NOTIFICATION_DECODED_PAYLOAD_BYTES = 2048;
	static final int MAX_CLIPBOARD_DECODED_BYTES = 65536;
	static final int MAX_CLIPBOARD_ENCODED_BYTES = 87384; // ceil(65536 * 4 / 3) with padding
	// A read reply must fit whole in the session's outbound staging slice.
	static final int MAX_CLIPBOARD_READ_TEXT_BYTES =
			((TerminalSession.OUTBOUND_STAGE_LIMIT - 9) / 4) * 3;
	static final int MAX_CLIPBOARD_SELECTION_BYTES = 8;
	static final String DEFAULT_CLIPBOARD_SELECTION = "c";

	static final class Result<T> {
		final ParseStatus status;
		final T value;

		private Result(ParseStatus status, T value) {
			this.status = status;
			this.value = value;
		}
	}

	static final class NotificationChunk {
		final String id;
		final String occurrenceId;
		final PayloadType payloadType;
		final String text;
		final TerminalNotification.Urgency urgency;
		final TerminalNotification.Occasion occasion;
		final boolean occasionSpecified;
		final boolean done;
		final boolean close;

		NotificationChunk(String id, String occurrenceId, PayloadType payloadType, String text,
				TerminalNotification.Urgency urgency, TerminalNotification.Occasion occasion,
				boolean occasionSpecified, boolean done, boolean close) {
			this.id = id;
			this.occurrenceId = occurrenceId;
			this.payloadType = payloadType;
			this.text = text;
			this.urgency = urgency;
			this.occasion = occasion;
			this.occasionSpecified = occasionSpecified;
			this.done = done;
			this.close = close;
		}
	}

	private static final class Base64Result {
		final ParseStatus status;
		final byte[] data;

		Base64Result(ParseStatus status, byte[] data) {
			this.status = status;
			this.data = data;
		}
	}

	private static final class Metadata {
		String id = "";
		String occurrenceId = "";
		PayloadType payloadType = PayloadType.TITLE;
		TerminalNotification.Urgency urgency = TerminalNotification.Urgency.NORMAL;
		TerminalNotification.Occasion occasion = TerminalNotification.Occasion.ALWAYS;
		boolean occasionSpecified;
		boolean base64;
		boolean done = true;
		boolean close;
		boolean unsupportedPayload;
	}

	private GhosttyOscProtocol() {
	}

	static Result<NotificationChunk> parseNotification(byte[] content, int offset, int length) {
		if (!validSlice(content, offset, length)) return failure(ParseStatus.MALFORMED);
		if (!startsWithAscii(content, offset, length, "99;")) return failure(ParseStatus.MALFORMED);

		int start = offset + 3;
		int end = offset + length;
		int metaEnd = indexOf(content, start, end, (byte) ';');
		if (metaEnd < 0) {
			// Kitty notification query form: OSC 99 ; ?
			if (length == 4 && content[start] == '?') return failure(ParseStatus.IGNORED);
			return failure(ParseStatus.MALFORMED);
		}

		int metaLength = metaEnd - start;
		if (metaLength > MAX_NOTIFICATION_METADATA_BYTES) return failure(ParseStatus.OVERSIZE);

		Metadata metadata = new Metadata();
		boolean[] seenKeys = new boolean[128];
		int pos = start;
		while (pos < metaEnd) {
			int colon = indexOf(content, pos, metaEnd, (byte) ':');
			int pairEnd = colon < 0 ? metaEnd : colon;
			for (int i = pos; i < pairEnd; i++) {
				int b = content[i] & 0xFF;
				if (b < 0x21 || b > 0x7E) return failure(ParseStatus.MALFORMED);
			}
			// Kitty metadata pairs split on the first '='; unknown values may contain '='.
			int eq = indexOf(content, pos, pairEnd, (byte) '=');
			if (eq <= pos || eq - pos != 1) return failure(ParseStatus.MALFORMED);

			int keyByte = content[pos] & 0xFF;
			if (!isAsciiLetter(keyByte)) return failure(ParseStatus.MALFORMED);
			if (isKnownNotificationKey(keyByte)) {
				if (seenKeys[keyByte]) return failure(ParseStatus.MALFORMED);
				seenKeys[keyByte] = true;
			}

			String value = ascii(content, eq + 1, pairEnd - eq - 1);
			char key = (char) keyByte;
			switch (key) {
				case 'i':
					if (!validId(value)) return failure(ParseStatus.MALFORMED);
					metadata.id = value;
					break;
				case 'o':
					if ("always".equals(value)) {
						metadata.occasion = TerminalNotification.Occasion.ALWAYS;
						metadata.occasionSpecified = true;
					} else if ("unfocused".equals(value)) {
						metadata.occasion = TerminalNotification.Occasion.UNFOCUSED;
						metadata.occasionSpecified = true;
					} else if ("invisible".equals(value)) {
						metadata.occasion = TerminalNotification.Occasion.INVISIBLE;
						metadata.occasionSpecified = true;
					} else if (validId(value)) {
						// Legacy fork extension: o=<id> as occurrence id, best-effort vs Kitty's occasion.
						metadata.occurrenceId = value;
					} else return failure(ParseStatus.MALFORMED);
					break;
				case 'd':
					if ("1".equals(value)) metadata.done = true;
					else if ("0".equals(value)) metadata.done = false;
					else return failure(ParseStatus.MALFORMED);
					break;
				case 'e':
					if ("raw".equals(value) || "0".equals(value)) metadata.base64 = false;
					else if ("base64".equals(value) || "1".equals(value)) metadata.base64 = true;
					else return failure(ParseStatus.MALFORMED);
					break;
				case 'p':
					if ("title".equals(value)) metadata.payloadType = PayloadType.TITLE;
					else if ("body".equals(value)) metadata.payloadType = PayloadType.BODY;
					else if ("close".equals(value)) metadata.close = true;
					else metadata.unsupportedPayload = true;
					break;
				case 'u':
					if ("low".equals(value) || "0".equals(value)) metadata.urgency = TerminalNotification.Urgency.LOW;
					else if ("normal".equals(value) || "1".equals(value)) metadata.urgency = TerminalNotification.Urgency.NORMAL;
					else if ("critical".equals(value) || "2".equals(value)) metadata.urgency = TerminalNotification.Urgency.CRITICAL;
					else return failure(ParseStatus.MALFORMED);
					break;
				case 'a':
					if (!validActionList(value)) return failure(ParseStatus.MALFORMED);
					break;
				default:
					// Kitty ignores unknown metadata keys (f, t, c, g, n, s, w, N, ...) individually.
					break;
			}
			if (colon < 0) break;
			pos = colon + 1;
			if (pos == metaEnd) return failure(ParseStatus.MALFORMED);
		}
		if (metadata.unsupportedPayload) return failure(ParseStatus.IGNORED);

		int payloadStart = metaEnd + 1;
		int payloadLength = end - payloadStart;
		String text;
		if (!metadata.base64) {
			if (payloadLength > MAX_NOTIFICATION_PLAIN_PAYLOAD_BYTES) return failure(ParseStatus.OVERSIZE);
			text = decodeUtf8Strict(content, payloadStart, payloadLength);
			if (text == null) return failure(ParseStatus.MALFORMED);
		} else {
			if (payloadLength > MAX_NOTIFICATION_ENCODED_PAYLOAD_BYTES) return failure(ParseStatus.OVERSIZE);
			Base64Result decoded = decodeBase64Strict(content, payloadStart, payloadLength,
					MAX_NOTIFICATION_DECODED_PAYLOAD_BYTES);
			if (decoded.status != ParseStatus.OK) return failure(decoded.status);
			text = decodeUtf8Strict(decoded.data, 0, decoded.data.length);
			if (text == null) return failure(ParseStatus.MALFORMED);
		}
		if (metadata.close && !text.isEmpty()) return failure(ParseStatus.MALFORMED);
		boolean singleLine = metadata.payloadType == PayloadType.TITLE;
		String sanitized = sanitizeText(text, singleLine);
		return ok(new NotificationChunk(metadata.id, metadata.occurrenceId, metadata.payloadType, sanitized,
				metadata.urgency, metadata.occasion, metadata.occasionSpecified,
				metadata.done || metadata.close, metadata.close));
	}

	static Result<TerminalClipboardRequest> parseClipboard(byte[] content, int offset, int length,
			Terminator terminator, String allowedSelections) {
		if (!validSlice(content, offset, length)) return failure(ParseStatus.MALFORMED);
		if (terminator == null) return failure(ParseStatus.MALFORMED);
		if (!startsWithAscii(content, offset, length, "52;")) return failure(ParseStatus.MALFORMED);
		if (allowedSelections == null) allowedSelections = DEFAULT_CLIPBOARD_SELECTION;

		int start = offset + 3;
		int end = offset + length;
		int separator = indexOf(content, start, end, (byte) ';');
		if (separator < 0) return failure(ParseStatus.MALFORMED);

		int selectionLength = separator - start;
		if (selectionLength > MAX_CLIPBOARD_SELECTION_BYTES) return failure(ParseStatus.MALFORMED);
		String selection;
		if (selectionLength == 0) {
			selection = DEFAULT_CLIPBOARD_SELECTION;
		} else {
			for (int i = start; i < separator; i++) {
				int b = content[i] & 0xFF;
				if (!isAsciiAlnum(b)) return failure(ParseStatus.MALFORMED);
			}
			if (selectionLength != 1) return failure(ParseStatus.IGNORED);
			selection = ascii(content, start, 1);
		}
		if (selection.length() != 1 || allowedSelections.indexOf(selection.charAt(0)) < 0)
			return failure(ParseStatus.IGNORED);

		int payloadStart = separator + 1;
		int payloadLength = end - payloadStart;
		if (payloadLength == 0) {
			return ok(new TerminalClipboardRequest(selection, TerminalClipboardRequest.Kind.CLEAR, null, terminator));
		}
		if (payloadLength == 1 && content[payloadStart] == '?') {
			return ok(new TerminalClipboardRequest(selection, TerminalClipboardRequest.Kind.READ, null, terminator));
		}
		if (payloadLength > MAX_CLIPBOARD_ENCODED_BYTES) return failure(ParseStatus.OVERSIZE);
		Base64Result decoded = decodeBase64Strict(content, payloadStart, payloadLength, MAX_CLIPBOARD_DECODED_BYTES);
		if (decoded.status != ParseStatus.OK) return failure(decoded.status);
		String text = decodeUtf8Strict(decoded.data, 0, decoded.data.length);
		if (text == null) return failure(ParseStatus.MALFORMED);
		return ok(new TerminalClipboardRequest(selection, TerminalClipboardRequest.Kind.WRITE, text, terminator));
	}

	static byte[] encodeEmptyClipboardReply(String selection, Terminator terminator) {
		if (selection == null || selection.length() != 1 || !isAsciiAlnum(selection.charAt(0)) || terminator == null)
			throw new IllegalArgumentException("Invalid clipboard reply");
		byte[] reply = new byte[terminator == Terminator.BEL ? 8 : 9];
		reply[0] = 0x1B;
		reply[1] = ']';
		reply[2] = '5';
		reply[3] = '2';
		reply[4] = ';';
		reply[5] = (byte) selection.charAt(0);
		reply[6] = ';';
		if (terminator == Terminator.BEL) {
			reply[7] = 0x07;
		} else {
			reply[7] = 0x1B;
			reply[8] = '\\';
		}
		return reply;
	}

	/** Encodes an OSC 52 clipboard read reply; empty, null or oversized text replies empty. */
	static byte[] encodeClipboardReply(String selection, String clipboardText, Terminator terminator) {
		if (selection == null || selection.length() != 1 || !isAsciiAlnum(selection.charAt(0)) || terminator == null)
			throw new IllegalArgumentException("Invalid clipboard reply");
		if (clipboardText == null || clipboardText.isEmpty())
			return encodeEmptyClipboardReply(selection, terminator);
		// UTF-8 bytes are never fewer than UTF-16 units; avoid getBytes for huge text.
		if (clipboardText.length() > MAX_CLIPBOARD_READ_TEXT_BYTES)
			return encodeEmptyClipboardReply(selection, terminator);
		byte[] data = clipboardText.getBytes(StandardCharsets.UTF_8);
		if (data.length > MAX_CLIPBOARD_READ_TEXT_BYTES)
			return encodeEmptyClipboardReply(selection, terminator);
		String encoded = encodeBase64(data);
		int terminatorLength = terminator == Terminator.BEL ? 1 : 2;
		byte[] reply = new byte[5 + 1 + 1 + encoded.length() + terminatorLength];
		reply[0] = 0x1B;
		reply[1] = ']';
		reply[2] = '5';
		reply[3] = '2';
		reply[4] = ';';
		reply[5] = (byte) selection.charAt(0);
		reply[6] = ';';
		for (int i = 0; i < encoded.length(); i++) reply[7 + i] = (byte) encoded.charAt(i);
		int tail = 7 + encoded.length();
		if (terminator == Terminator.BEL) {
			reply[tail] = 0x07;
		} else {
			reply[tail] = 0x1B;
			reply[tail + 1] = '\\';
		}
		return reply;
	}

	private static String encodeBase64(byte[] data) {
		char[] alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();
		StringBuilder out = new StringBuilder((data.length + 2) / 3 * 4);
		int i = 0;
		while (i + 3 <= data.length) {
			int v = ((data[i] & 0xFF) << 16) | ((data[i + 1] & 0xFF) << 8) | (data[i + 2] & 0xFF);
			out.append(alphabet[(v >>> 18) & 63]).append(alphabet[(v >>> 12) & 63])
					.append(alphabet[(v >>> 6) & 63]).append(alphabet[v & 63]);
			i += 3;
		}
		int remaining = data.length - i;
		if (remaining == 1) {
			int v = (data[i] & 0xFF) << 16;
			out.append(alphabet[(v >>> 18) & 63]).append(alphabet[(v >>> 12) & 63]).append("==");
		} else if (remaining == 2) {
			int v = ((data[i] & 0xFF) << 16) | ((data[i + 1] & 0xFF) << 8);
			out.append(alphabet[(v >>> 18) & 63]).append(alphabet[(v >>> 12) & 63])
					.append(alphabet[(v >>> 6) & 63]).append('=');
		}
		return out.toString();
	}

	/** Reassembles bounded OSC 99 chunks keyed by notification id and occurrence id. */
	static final class NotificationAssembler {
		static final int MAX_PENDING_NOTIFICATIONS = 4;
		static final int MAX_ASSEMBLED_BYTES = 4096;
		static final int MAX_TITLE_CHARS = 1024;
		static final int MAX_BODY_CHARS = 4096;

		private static final class Entry {
			final String id;
			final String occurrenceId;
			final StringBuilder title = new StringBuilder();
			final StringBuilder body = new StringBuilder();
			int bytes;
			TerminalNotification.Urgency urgency = TerminalNotification.Urgency.NORMAL;
			TerminalNotification.Occasion occasion = TerminalNotification.Occasion.ALWAYS;

			Entry(String id, String occurrenceId) {
				this.id = id;
				this.occurrenceId = occurrenceId;
			}
		}

		private final ArrayList<Entry> entries = new ArrayList<>(MAX_PENDING_NOTIFICATIONS);
		private int bufferedBytes;

		TerminalNotification add(NotificationChunk chunk) {
			if (chunk == null) return null;
			if (chunk.close) {
				if (chunk.id.isEmpty()) return null;
				for (int i = entries.size() - 1; i >= 0; i--) {
					Entry entry = entries.get(i);
					if (entry.id.equals(chunk.id)
							&& (chunk.occurrenceId.isEmpty() || entry.occurrenceId.equals(chunk.occurrenceId))) {
						entries.remove(i);
						bufferedBytes -= entry.bytes;
					}
				}
				return new TerminalNotification(chunk.id, chunk.occurrenceId, "", "", chunk.urgency, true);
			}
			int chunkBytes = utf8Length(chunk.text);
			if (chunkBytes > MAX_ASSEMBLED_BYTES) return null;
			Entry existing = find(chunk.id, chunk.occurrenceId);
			if (existing == null) {
				if (chunk.done) {
					if (chunk.payloadType == PayloadType.TITLE) {
						if (chunk.text.length() > MAX_TITLE_CHARS) return null;
						return new TerminalNotification(chunk.id, chunk.occurrenceId, chunk.text, "",
							chunk.urgency, chunk.occasion);
					}
					if (chunk.text.length() > MAX_BODY_CHARS) return null;
					return new TerminalNotification(chunk.id, chunk.occurrenceId, "", chunk.text,
						chunk.urgency, chunk.occasion);
				}
				if (entries.size() >= MAX_PENDING_NOTIFICATIONS) return null;
				if (bufferedBytes + chunkBytes > MAX_ASSEMBLED_BYTES) return null;
				if (chunk.payloadType == PayloadType.TITLE && chunk.text.length() > MAX_TITLE_CHARS) return null;
				if (chunk.payloadType == PayloadType.BODY && chunk.text.length() > MAX_BODY_CHARS) return null;
				existing = new Entry(chunk.id, chunk.occurrenceId);
				existing.urgency = chunk.urgency;
				existing.occasion = chunk.occasion;
				append(existing, chunk, chunkBytes);
				entries.add(existing);
				bufferedBytes += chunkBytes;
				return null;
			}
			if (bufferedBytes + chunkBytes > MAX_ASSEMBLED_BYTES) {
				remove(existing);
				return null;
			}
			if (chunk.payloadType == PayloadType.TITLE) {
				if (existing.title.length() + chunk.text.length() > MAX_TITLE_CHARS) {
					remove(existing);
					return null;
				}
			} else if (existing.body.length() + chunk.text.length() > MAX_BODY_CHARS) {
				remove(existing);
				return null;
			}
			append(existing, chunk, chunkBytes);
			existing.urgency = chunk.urgency;
			if (chunk.occasionSpecified) existing.occasion = chunk.occasion;
			bufferedBytes += chunkBytes;
			if (!chunk.done) return null;
			entries.remove(existing);
			bufferedBytes -= existing.bytes;
			return new TerminalNotification(existing.id, existing.occurrenceId, existing.title.toString(),
					existing.body.toString(), existing.urgency, existing.occasion);
		}

		void clear() {
			entries.clear();
			bufferedBytes = 0;
		}

		int pendingCount() {
			return entries.size();
		}

		int bufferedBytes() {
			return bufferedBytes;
		}

		private Entry find(String id, String occurrenceId) {
			for (int i = 0; i < entries.size(); i++) {
				Entry entry = entries.get(i);
				if (entry.id.equals(id) && entry.occurrenceId.equals(occurrenceId)) return entry;
			}
			return null;
		}

		private void append(Entry entry, NotificationChunk chunk, int chunkBytes) {
			if (chunk.payloadType == PayloadType.TITLE) entry.title.append(chunk.text);
			else entry.body.append(chunk.text);
			entry.bytes += chunkBytes;
		}

		private void remove(Entry entry) {
			if (entries.remove(entry)) bufferedBytes -= entry.bytes;
		}
	}

	private static boolean validId(String value) {
		if (value.isEmpty() || value.length() > MAX_NOTIFICATION_ID_BYTES) return false;
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
					|| c == '.' || c == '_' || c == '-' || c == '+';
			if (!ok) return false;
		}
		return true;
	}

	private static boolean isKnownNotificationKey(int keyByte) {
		return keyByte == 'i' || keyByte == 'o' || keyByte == 'd' || keyByte == 'e'
				|| keyByte == 'p' || keyByte == 'u' || keyByte == 'a';
	}

	private static boolean validActionList(String value) {
		if (value.isEmpty()) return false;
		int tokenStart = 0;
		while (true) {
			int comma = value.indexOf(',', tokenStart);
			int tokenEnd = comma < 0 ? value.length() : comma;
			if (!validActionToken(value, tokenStart, tokenEnd)) return false;
			if (comma < 0) return true;
			tokenStart = comma + 1;
		}
	}

	private static boolean validActionToken(String value, int start, int end) {
		if (start >= end) return false;
		int i = start;
		if (value.charAt(i) == '-') i++;
		if (i >= end || value.charAt(i) == '-') return false;
		for (; i < end; i++) {
			char c = value.charAt(i);
			boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
					|| c == '_' || c == '-';
			if (!ok) return false;
		}
		return true;
	}

	static String sanitizeText(String raw, boolean singleLine) {
		StringBuilder out = new StringBuilder(raw.length());
		for (int i = 0; i < raw.length(); ) {
			int codePoint = raw.codePointAt(i);
			i += Character.charCount(codePoint);
			if (codePoint == '\r') {
				if (i < raw.length() && raw.charAt(i) == '\n') i++;
				out.append(singleLine ? ' ' : '\n');
				continue;
			}
			if (codePoint == '\n') {
				out.append(singleLine ? ' ' : '\n');
				continue;
			}
			if (codePoint == '\t') {
				out.append(' ');
				continue;
			}
			if (codePoint == 0x2028 || codePoint == 0x2029) {
				out.append(singleLine ? ' ' : '\n');
				continue;
			}
			if (codePoint < 0x20 || (codePoint >= 0x7F && codePoint <= 0x9F)) continue;
			if (isBidiControl(codePoint)) continue;
			int type = Character.getType(codePoint);
			if (type == Character.CONTROL || type == Character.FORMAT || type == Character.SURROGATE
					|| type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR) continue;
			out.appendCodePoint(codePoint);
		}
		return out.toString();
	}

	private static boolean isBidiControl(int codePoint) {
		return codePoint == 0x061C || codePoint == 0x200E || codePoint == 0x200F
				|| (codePoint >= 0x202A && codePoint <= 0x202E)
				|| (codePoint >= 0x2066 && codePoint <= 0x2069);
	}

	private static Base64Result decodeBase64Strict(byte[] content, int offset, int length, int maxDecoded) {
		if (length == 0) return new Base64Result(ParseStatus.OK, new byte[0]);
		int padding = 0;
		while (padding < length && content[offset + length - 1 - padding] == '=') padding++;
		if (padding > 2) return new Base64Result(ParseStatus.MALFORMED, null);
		int dataLength = length - padding;
		if (dataLength == 0) return new Base64Result(ParseStatus.MALFORMED, null);
		if (padding > 0 && length % 4 != 0) return new Base64Result(ParseStatus.MALFORMED, null);
		if (padding == 1 && dataLength % 4 != 3) return new Base64Result(ParseStatus.MALFORMED, null);
		if (padding == 2 && dataLength % 4 != 2) return new Base64Result(ParseStatus.MALFORMED, null);
		int remainder = dataLength % 4;
		if (remainder == 1) return new Base64Result(ParseStatus.MALFORMED, null);
		for (int i = 0; i < dataLength; i++) {
			if (base64Value(content[offset + i]) < 0) return new Base64Result(ParseStatus.MALFORMED, null);
		}
		if (remainder == 2 && (base64Value(content[offset + dataLength - 1]) & 0x0F) != 0)
			return new Base64Result(ParseStatus.MALFORMED, null);
		if (remainder == 3 && (base64Value(content[offset + dataLength - 1]) & 0x03) != 0)
			return new Base64Result(ParseStatus.MALFORMED, null);
		long decodedLength = (dataLength / 4L) * 3L + (remainder == 2 ? 1 : (remainder == 3 ? 2 : 0));
		if (decodedLength > maxDecoded) return new Base64Result(ParseStatus.OVERSIZE, null);
		byte[] decoded = new byte[(int) decodedLength];
		int in = offset;
		int out = 0;
		int fullGroups = dataLength / 4;
		for (int group = 0; group < fullGroups; group++) {
			int a = base64Value(content[in++]);
			int b = base64Value(content[in++]);
			int c = base64Value(content[in++]);
			int d = base64Value(content[in++]);
			decoded[out++] = (byte) ((a << 2) | (b >>> 4));
			decoded[out++] = (byte) (((b & 0x0F) << 4) | (c >>> 2));
			decoded[out++] = (byte) (((c & 0x03) << 6) | d);
		}
		if (remainder == 2) {
			int a = base64Value(content[in++]);
			int b = base64Value(content[in]);
			decoded[out] = (byte) ((a << 2) | (b >>> 4));
		} else if (remainder == 3) {
			int a = base64Value(content[in++]);
			int b = base64Value(content[in++]);
			int c = base64Value(content[in]);
			decoded[out++] = (byte) ((a << 2) | (b >>> 4));
			decoded[out] = (byte) (((b & 0x0F) << 4) | (c >>> 2));
		}
		return new Base64Result(ParseStatus.OK, decoded);
	}

	private static int base64Value(byte b) {
		if (b >= 'A' && b <= 'Z') return b - 'A';
		if (b >= 'a' && b <= 'z') return b - 'a' + 26;
		if (b >= '0' && b <= '9') return b - '0' + 52;
		if (b == '+') return 62;
		if (b == '/') return 63;
		return -1;
	}

	private static String decodeUtf8Strict(byte[] data, int offset, int length) {
		CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
				.onMalformedInput(CodingErrorAction.REPORT)
				.onUnmappableCharacter(CodingErrorAction.REPORT);
		try {
			return decoder.decode(ByteBuffer.wrap(data, offset, length)).toString();
		} catch (CharacterCodingException e) {
			return null;
		}
	}

	private static int utf8Length(String value) {
		return value.getBytes(StandardCharsets.UTF_8).length;
	}

	private static boolean validSlice(byte[] content, int offset, int length) {
		return content != null && offset >= 0 && length >= 0 && offset <= content.length - length;
	}

	private static boolean startsWithAscii(byte[] content, int offset, int length, String prefix) {
		if (length < prefix.length()) return false;
		for (int i = 0; i < prefix.length(); i++) {
			if ((content[offset + i] & 0xFF) != prefix.charAt(i)) return false;
		}
		return true;
	}

	private static int indexOf(byte[] content, int from, int to, byte needle) {
		for (int i = from; i < to; i++) {
			if (content[i] == needle) return i;
		}
		return -1;
	}

	private static String ascii(byte[] content, int offset, int length) {
		char[] chars = new char[length];
		for (int i = 0; i < length; i++) chars[i] = (char) (content[offset + i] & 0xFF);
		return new String(chars);
	}

	private static boolean isAsciiLetter(int b) {
		return (b >= 'A' && b <= 'Z') || (b >= 'a' && b <= 'z');
	}

	private static boolean isAsciiAlnum(int b) {
		return (b >= '0' && b <= '9') || (b >= 'A' && b <= 'Z') || (b >= 'a' && b <= 'z');
	}

	private static <T> Result<T> ok(T value) {
		return new Result<>(ParseStatus.OK, value);
	}

	private static <T> Result<T> failure(ParseStatus status) {
		return new Result<>(status, null);
	}

}
