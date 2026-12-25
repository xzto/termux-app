package com.termux.terminal;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import junit.framework.TestCase;

public class GhosttyOscProtocolTest extends TestCase {

	private static byte[] bytes(String value) {
		return value.getBytes(StandardCharsets.UTF_8);
	}

	private static byte[] concat(byte[]... parts) {
		int length = 0;
		for (byte[] part : parts) length += part.length;
		byte[] result = new byte[length];
		int pos = 0;
		for (byte[] part : parts) {
			System.arraycopy(part, 0, result, pos, part.length);
			pos += part.length;
		}
		return result;
	}

	private static String repeat(char c, int count) {
		char[] chars = new char[count];
		Arrays.fill(chars, c);
		return new String(chars);
	}

	private static String base64(byte[] data) {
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

	private static GhosttyOscProtocol.NotificationChunk parseChunk(String content) {
		GhosttyOscProtocol.Result<GhosttyOscProtocol.NotificationChunk> result =
				GhosttyOscProtocol.parseNotification(bytes(content), 0, bytes(content).length);
		assertEquals(GhosttyOscProtocol.ParseStatus.OK, result.status);
		return result.value;
	}

	private static GhosttyOscProtocol.ParseStatus parseStatus(byte[] content) {
		return GhosttyOscProtocol.parseNotification(content, 0, content.length).status;
	}

	private static GhosttyOscProtocol.Result<TerminalClipboardRequest> parseClipboard(String content,
			GhosttyOscProtocol.Terminator terminator, String allowed) {
		byte[] data = bytes(content);
		return GhosttyOscProtocol.parseClipboard(data, 0, data.length, terminator, allowed);
	}

	public void testParsesPlainTitleAndBodyMetadata() {
		GhosttyOscProtocol.NotificationChunk title = parseChunk("99;i=n1:d=1:p=title:u=critical;Alert");
		assertEquals("n1", title.id);
		assertEquals("", title.occurrenceId);
		assertTrue(title.done);
		assertEquals(GhosttyOscProtocol.PayloadType.TITLE, title.payloadType);
		assertEquals(TerminalNotification.Urgency.CRITICAL, title.urgency);
		assertEquals(TerminalNotification.Occasion.ALWAYS, title.occasion);
		assertEquals("Alert", title.text);

		GhosttyOscProtocol.NotificationChunk defaults = parseChunk("99;;Hello");
		assertEquals("", defaults.id);
		assertEquals(GhosttyOscProtocol.PayloadType.TITLE, defaults.payloadType);
		assertEquals(TerminalNotification.Urgency.NORMAL, defaults.urgency);
		assertEquals(TerminalNotification.Occasion.ALWAYS, defaults.occasion);
		assertTrue(defaults.done);
		assertEquals("Hello", defaults.text);

		GhosttyOscProtocol.NotificationChunk partial = parseChunk("99;i=n1:d=0:o=unfocused:p=title;Part");
		assertFalse(partial.done);
		assertEquals(TerminalNotification.Occasion.UNFOCUSED, partial.occasion);
		GhosttyOscProtocol.NotificationChunk invisible = parseChunk("99;o=invisible:p=title;Hidden");
		assertTrue(invisible.done);
		assertEquals(TerminalNotification.Occasion.INVISIBLE, invisible.occasion);
		GhosttyOscProtocol.NotificationChunk always = parseChunk("99;o=always:p=body;Shown");
		assertEquals(TerminalNotification.Occasion.ALWAYS, always.occasion);

		GhosttyOscProtocol.NotificationChunk rawEncoding = parseChunk("99;e=raw:d=1:p=body;body text");
		assertEquals("body text", rawEncoding.text);
		GhosttyOscProtocol.NotificationChunk activation = parseChunk("99;a=focus:d=1:p=body;hi");
		assertEquals("hi", activation.text);
		GhosttyOscProtocol.NotificationChunk plusId = parseChunk("99;i=foo+bar:d=1:p=body;Hi");
		assertEquals("foo+bar", plusId.id);
	}

	public void testUnknownMetadataAndUnsupportedPayloads() {
		for (String key : new String[]{"f", "t", "c", "g", "n", "s", "w", "b", "x"}) {
			GhosttyOscProtocol.NotificationChunk chunk =
				parseChunk("99;i=n1:" + key + "=1:p=body;Hi");
			assertEquals(key, "n1", chunk.id);
			assertEquals(key, GhosttyOscProtocol.PayloadType.BODY, chunk.payloadType);
			assertEquals(key, "Hi", chunk.text);
			assertTrue(key, chunk.done);
			assertEquals(key, TerminalNotification.Occasion.ALWAYS, chunk.occasion);
		}
		assertEquals(GhosttyOscProtocol.ParseStatus.OK, parseStatus(bytes("99;t=Title:x=1;Hello")));
		assertEquals(GhosttyOscProtocol.ParseStatus.OK, parseStatus(bytes("99;N=Upper:d=1:p=body;Hi")));
		assertEquals(GhosttyOscProtocol.ParseStatus.OK,
				parseStatus(bytes("99;n=one:n=two:t=image/png:t=image/png:d=1:p=body;Hi")));
		assertEquals(GhosttyOscProtocol.ParseStatus.OK,
				parseStatus(bytes("99;f=YXBw==:t=image=1:d=1:p=body;Hi")));
		assertEquals(GhosttyOscProtocol.ParseStatus.OK, parseStatus(bytes("99;x=1=y;hi")));
		for (String ignored : new String[]{"icon", "buttons", "query", "sound", "sounds", "unknown"}) {
			assertEquals(ignored, GhosttyOscProtocol.ParseStatus.IGNORED,
				parseStatus(bytes("99;d=1:p=" + ignored + ";abc")));
		}
	}

	public void testActionListsAndLegacyOccurrenceId() {
		for (String actions : new String[]{"focus", "focus,report", "-focus", "notify,-report,unknown",
				"bogus"}) {
			GhosttyOscProtocol.NotificationChunk chunk =
				parseChunk("99;a=" + actions + ":d=1:p=body;hi");
			assertEquals(actions, "hi", chunk.text);
		}

		GhosttyOscProtocol.NotificationChunk legacy = parseChunk("99;i=n1:o=occ1:d=1:p=title;Alert");
		assertEquals("n1", legacy.id);
		assertEquals("occ1", legacy.occurrenceId);
		assertEquals(TerminalNotification.Occasion.ALWAYS, legacy.occasion);
		assertFalse(legacy.occasionSpecified);

		GhosttyOscProtocol.NotificationChunk unfocused = parseChunk("99;i=n1:o=unfocused:d=1;p=title;Alert");
		assertEquals("", unfocused.occurrenceId);
		assertEquals(TerminalNotification.Occasion.UNFOCUSED, unfocused.occasion);
		assertTrue(unfocused.occasionSpecified);

		GhosttyOscProtocol.NotificationAssembler assembler = new GhosttyOscProtocol.NotificationAssembler();
		assertNull(assembler.add(parseChunk("99;i=n1:o=occ1:d=0:p=title;Alert")));
		TerminalNotification assembled = assembler.add(parseChunk("99;i=n1:o=occ1:d=1:p=body;Body"));
		assertNotNull(assembled);
		assertEquals("n1", assembled.id);
		assertEquals("occ1", assembled.occurrenceId);
		assertEquals("Alert", assembled.title);
		assertEquals("Body", assembled.body);
		assertEquals(TerminalNotification.Occasion.ALWAYS, assembled.occasion);
	}

	public void testSanitizesControlsAndBidiCharacters() {
		GhosttyOscProtocol.NotificationChunk title =
				parseChunk("99;d=1:p=title;Hello\r\nWorld\t!\u0007");
		assertEquals("Hello World !", title.text);
		GhosttyOscProtocol.NotificationChunk body = parseChunk(
				"99;d=1:p=body;Line1\r\nLine2\u202E\u2066\u200B\u0000\u009B");
		assertEquals("Line1\nLine2", body.text);
	}

	public void testRejectsMalformedAndUnsupportedNotificationForms() {
		assertEquals(GhosttyOscProtocol.ParseStatus.MALFORMED, parseStatus(bytes("99;d=1")));
		assertEquals(GhosttyOscProtocol.ParseStatus.MALFORMED, parseStatus(bytes("99;d;x")));
		assertEquals(GhosttyOscProtocol.ParseStatus.MALFORMED, parseStatus(bytes("99;=1;x")));
		assertEquals(GhosttyOscProtocol.ParseStatus.MALFORMED, parseStatus(bytes("99;d=1:d=0;x")));
		assertEquals(GhosttyOscProtocol.ParseStatus.MALFORMED, parseStatus(bytes("99;e=bogus;x")));
		assertEquals(GhosttyOscProtocol.ParseStatus.MALFORMED, parseStatus(bytes("99;u=urgent;x")));
		assertEquals(GhosttyOscProtocol.ParseStatus.MALFORMED, parseStatus(bytes("99;i=bad/id;x")));
		assertEquals(GhosttyOscProtocol.ParseStatus.MALFORMED, parseStatus(bytes("99;a=;x")));
		assertEquals(GhosttyOscProtocol.ParseStatus.MALFORMED, parseStatus(bytes("99;a=focus,;x")));
		assertEquals(GhosttyOscProtocol.ParseStatus.MALFORMED, parseStatus(bytes("99;a=focus,,report;x")));
		assertEquals(GhosttyOscProtocol.ParseStatus.MALFORMED, parseStatus(bytes("99;a=-;x")));
		assertEquals(GhosttyOscProtocol.ParseStatus.MALFORMED, parseStatus(bytes("99;o=bad/id;x")));
		assertEquals(GhosttyOscProtocol.ParseStatus.MALFORMED, parseStatus(bytes("99;o=;x")));
		assertEquals(GhosttyOscProtocol.ParseStatus.MALFORMED, parseStatus(bytes("99;d=1:;x")));
		assertEquals(GhosttyOscProtocol.ParseStatus.MALFORMED, parseStatus(bytes("99;1=x;hi")));
		assertEquals(GhosttyOscProtocol.ParseStatus.MALFORMED,
				parseStatus(concat(bytes("99;d=1:p=body;"), new byte[]{(byte) 0xC3, 0x28})));
		assertEquals(GhosttyOscProtocol.ParseStatus.MALFORMED, parseStatus(bytes("98;d=1;x")));

		for (String ignored : new String[]{"99;?", "99;d=1:p=icon;abc", "99;d=1:p=buttons;abc",
				"99;d=1:p=query;abc", "99;d=1:p=sound;abc", "99;d=1:p=sounds;abc",
				"99;d=1:p=unknown;abc"}) {
			assertEquals(ignored, GhosttyOscProtocol.ParseStatus.IGNORED, parseStatus(bytes(ignored)));
		}
	}

	public void testNotificationSizeLimits() {
		assertEquals(GhosttyOscProtocol.ParseStatus.OK,
				parseStatus(bytes("99;d=1:p=body;" + repeat('a', GhosttyOscProtocol.MAX_NOTIFICATION_PLAIN_PAYLOAD_BYTES))));
		assertEquals(GhosttyOscProtocol.ParseStatus.OVERSIZE,
				parseStatus(bytes("99;d=1:p=body;" + repeat('a', GhosttyOscProtocol.MAX_NOTIFICATION_PLAIN_PAYLOAD_BYTES + 1))));

		byte[] maxDecoded = bytes(repeat('a', GhosttyOscProtocol.MAX_NOTIFICATION_DECODED_PAYLOAD_BYTES));
		String encodedMax = "99;d=1:e=base64:p=body;" + base64(maxDecoded);
		assertEquals(GhosttyOscProtocol.ParseStatus.OK, parseStatus(bytes(encodedMax)));
		byte[] tooMuchDecoded = bytes(repeat('a', GhosttyOscProtocol.MAX_NOTIFICATION_DECODED_PAYLOAD_BYTES + 1));
		assertEquals(GhosttyOscProtocol.ParseStatus.OVERSIZE,
				parseStatus(bytes("99;d=1:e=base64:p=body;" + base64(tooMuchDecoded))));
		assertEquals(GhosttyOscProtocol.ParseStatus.OVERSIZE,
				parseStatus(bytes("99;d=1:e=base64:p=body;" + repeat('A',
						GhosttyOscProtocol.MAX_NOTIFICATION_ENCODED_PAYLOAD_BYTES + 1))));

		StringBuilder metadata = new StringBuilder();
		for (int i = 0; i < 70; i++) metadata.append("a=b:");
		assertEquals(GhosttyOscProtocol.ParseStatus.OVERSIZE,
				parseStatus(bytes("99;" + metadata + ";x")));
	}

	public void testStrictBase64AndUtf8ForNotifications() {
		GhosttyOscProtocol.NotificationChunk padded = parseChunk("99;d=1:e=base64:p=title;SGVsbG8=");
		assertEquals("Hello", padded.text);
		GhosttyOscProtocol.NotificationChunk unpadded = parseChunk("99;d=1:e=base64:p=title;SGVsbG8");
		assertEquals("Hello", unpadded.text);
		GhosttyOscProtocol.NotificationChunk numeric = parseChunk("99;d=1:e=1:p=title;SGVsbG8");
		assertEquals("Hello", numeric.text);

		String[] malformed = {"SGVs bG8=", "SGVsbG8-", "SGVsbG8==", "SGVsbG8===", "A", "AB==", "//8="};
		for (String payload : malformed) {
			GhosttyOscProtocol.Result<GhosttyOscProtocol.NotificationChunk> result =
					GhosttyOscProtocol.parseNotification(bytes("99;d=1:e=base64:p=body;" + payload), 0,
							bytes("99;d=1:e=base64:p=body;" + payload).length);
			assertEquals(payload, GhosttyOscProtocol.ParseStatus.MALFORMED, result.status);
		}

		byte[] unicode = bytes("é");
		String encodedUnicode = "99;d=1:e=base64:p=body;" + base64(unicode);
		assertEquals("é", parseChunk(encodedUnicode).text);
	}

	public void testNotificationChunkAssemblyLimitsAndClearing() {
		GhosttyOscProtocol.NotificationAssembler assembler = new GhosttyOscProtocol.NotificationAssembler();
		assertNull(assembler.add(parseChunk("99;i=n1:d=0:p=title;Alert")));
		assertEquals(1, assembler.pendingCount());
		assertNull(assembler.add(parseChunk("99;i=n1:d=0:p=body;Hello ")));
		TerminalNotification notification = assembler.add(parseChunk("99;i=n1:d=1:p=body;world"));
		assertNotNull(notification);
		assertEquals("n1", notification.id);
		assertEquals("Alert", notification.title);
		assertEquals("Hello world", notification.body);
		assertEquals(0, assembler.pendingCount());
		assertEquals(0, assembler.bufferedBytes());

		assertNull(assembler.add(parseChunk("99;i=o1:d=0:p=body;one")));
		assertNull(assembler.add(parseChunk("99;i=o2:d=0:p=body;two")));
		assertEquals(2, assembler.pendingCount());
		assembler.clear();
		assertEquals(0, assembler.pendingCount());
		assertEquals(0, assembler.bufferedBytes());

		for (int i = 0; i < GhosttyOscProtocol.NotificationAssembler.MAX_PENDING_NOTIFICATIONS; i++) {
			assertNull(assembler.add(parseChunk("99;i=p" + i + ":d=0:p=body;x")));
		}
		assertEquals(GhosttyOscProtocol.NotificationAssembler.MAX_PENDING_NOTIFICATIONS, assembler.pendingCount());
		assertNull(assembler.add(parseChunk("99;i=overflow:d=0:p=body;x")));
		assertEquals(GhosttyOscProtocol.NotificationAssembler.MAX_PENDING_NOTIFICATIONS, assembler.pendingCount());
		assembler.clear();

		assertNull(assembler.add(parseChunk("99;i=big:d=0:p=body;" + repeat('a', 2000))));
		assertNull(assembler.add(parseChunk("99;i=big:d=0:p=body;" + repeat('a', 2000))));
		assertEquals(1, assembler.pendingCount());
		assertNull(assembler.add(parseChunk("99;i=big:d=0:p=body;" + repeat('a', 100))));
		assertEquals(0, assembler.pendingCount());
		assertEquals(0, assembler.bufferedBytes());

		assertNull(assembler.add(parseChunk("99;i=title:d=1:p=title;" + repeat('a',
				GhosttyOscProtocol.NotificationAssembler.MAX_TITLE_CHARS + 1))));
		assertNotNull(assembler.add(parseChunk("99;i=title:d=1:p=title;" + repeat('a',
				GhosttyOscProtocol.NotificationAssembler.MAX_TITLE_CHARS))));

		// An oversize partial title must not open a reassembly entry that a later body chunk completes.
		assertNull(assembler.add(parseChunk("99;i=partial:d=0:p=title;" + repeat('a',
				GhosttyOscProtocol.NotificationAssembler.MAX_TITLE_CHARS + 1))));
		assertEquals(0, assembler.pendingCount());
		assertEquals(0, assembler.bufferedBytes());
		TerminalNotification bodyOnly = assembler.add(parseChunk("99;i=partial:d=1:p=body;ok"));
		assertNotNull(bodyOnly);
		assertEquals("", bodyOnly.title);
		assertEquals("ok", bodyOnly.body);
	}

	public void testNotificationAssemblyPreservesOccasionAndShowcaseDefaults() {
		GhosttyOscProtocol.NotificationAssembler assembler = new GhosttyOscProtocol.NotificationAssembler();
		assertNull(assembler.add(parseChunk("99;i=showcase1:d=0;Protocol Showcase")));
		TerminalNotification chunked = assembler.add(
			parseChunk("99;i=showcase1:p=body;Chunked title and body via OSC 99"));
		assertNotNull(chunked);
		assertEquals("showcase1", chunked.id);
		assertEquals("Protocol Showcase", chunked.title);
		assertEquals("Chunked title and body via OSC 99", chunked.body);
		assertEquals(TerminalNotification.Occasion.ALWAYS, chunked.occasion);

		TerminalNotification single = assembler.add(
			parseChunk("99;;Simple OSC 99 notification from protocol-showcase"));
		assertNotNull(single);
		assertEquals("Simple OSC 99 notification from protocol-showcase", single.title);
		assertEquals("", single.body);
		assertEquals(TerminalNotification.Occasion.ALWAYS, single.occasion);

		assertNull(assembler.add(parseChunk("99;i=occ1:d=0:o=unfocused:p=title;Title")));
		TerminalNotification preserved = assembler.add(parseChunk("99;i=occ1:d=1:p=body;Body"));
		assertNotNull(preserved);
		assertEquals(TerminalNotification.Occasion.UNFOCUSED, preserved.occasion);
		assertEquals("Title", preserved.title);
		assertEquals("Body", preserved.body);

		assertNull(assembler.add(parseChunk("99;i=occ2:d=0:p=body;One")));
		TerminalNotification overridden = assembler.add(parseChunk("99;i=occ2:d=1:o=invisible:p=body;Two"));
		assertNotNull(overridden);
		assertEquals(TerminalNotification.Occasion.INVISIBLE, overridden.occasion);
		assertEquals("OneTwo", overridden.body);

		TerminalNotification singleOccasion = assembler.add(parseChunk("99;o=invisible:p=title;Hidden"));
		assertNotNull(singleOccasion);
		assertEquals(TerminalNotification.Occasion.INVISIBLE, singleOccasion.occasion);
	}

	public void testNotificationCloseAndSanitizedBounds() {
		GhosttyOscProtocol.NotificationChunk close = parseChunk("99;i=build:p=close;");
		assertTrue(close.close);
		assertTrue(close.done);
		assertEquals("build", close.id);
		assertTrue(close.text.isEmpty());

		GhosttyOscProtocol.NotificationAssembler assembler = new GhosttyOscProtocol.NotificationAssembler();
		assertNull(assembler.add(parseChunk("99;i=build:d=0;p=body;partial")));
		TerminalNotification closed = assembler.add(close);
		assertNotNull(closed);
		assertTrue(closed.close);
		assertEquals("build", closed.id);
		assertEquals(0, assembler.pendingCount());
		assertEquals(0, assembler.bufferedBytes());

		assertEquals(GhosttyOscProtocol.ParseStatus.MALFORMED,
			parseStatus(bytes("99;i=build:p=close;data")));
		assertNull(assembler.add(parseChunk("99;p=close;")));

		TerminalNotification sanitized = new TerminalNotification("id\u0007", "occ\u202E",
			"Title\r\n\u202E\u2066", "Body\u0007\u0000\u009B\nline",
			TerminalNotification.Urgency.CRITICAL);
		assertEquals("id", sanitized.id);
		assertEquals("occ", sanitized.occurrenceId);
		assertEquals("Title ", sanitized.title);
		assertEquals("Body\nline", sanitized.body);
		assertEquals(TerminalNotification.Urgency.CRITICAL, sanitized.urgency);
		assertEquals(TerminalNotification.Occasion.ALWAYS, sanitized.occasion);

		TerminalNotification occasioned = new TerminalNotification("id", "occ", "Title", "Body",
			TerminalNotification.Urgency.LOW, TerminalNotification.Occasion.INVISIBLE);
		assertEquals(TerminalNotification.Occasion.INVISIBLE, occasioned.occasion);
		TerminalNotification occasionedClose = new TerminalNotification("id", "occ", "", "",
			TerminalNotification.Urgency.NORMAL, TerminalNotification.Occasion.UNFOCUSED, true);
		assertEquals(TerminalNotification.Occasion.UNFOCUSED, occasionedClose.occasion);
		assertTrue(occasionedClose.close);

		StringBuilder longTitle = new StringBuilder();
		StringBuilder longBody = new StringBuilder();
		for (int i = 0; i < 5000; i++) {
			longTitle.append('T');
			longBody.append('B');
		}
		TerminalNotification bounded = new TerminalNotification("", "", longTitle.toString(), longBody.toString(), null);
		assertEquals(GhosttyOscProtocol.NotificationAssembler.MAX_TITLE_CHARS, bounded.title.length());
		assertEquals(GhosttyOscProtocol.NotificationAssembler.MAX_BODY_CHARS, bounded.body.length());
		assertEquals(TerminalNotification.Urgency.NORMAL, bounded.urgency);
	}

	public void testParsesClipboardRequests() {
		GhosttyOscProtocol.Result<TerminalClipboardRequest> write = parseClipboard("52;c;SGVsbG8=",
				GhosttyOscProtocol.Terminator.BEL, null);
		assertEquals(GhosttyOscProtocol.ParseStatus.OK, write.status);
		assertEquals(TerminalClipboardRequest.Kind.WRITE, write.value.kind);
		assertEquals("c", write.value.selection);
		assertEquals("Hello", write.value.text);
		assertEquals(5, write.value.decodedByteLength);
		assertEquals(GhosttyOscProtocol.Terminator.BEL, write.value.terminator);

		GhosttyOscProtocol.Result<TerminalClipboardRequest> unpadded = parseClipboard("52;;SGVsbG8",
				GhosttyOscProtocol.Terminator.ST, null);
		assertEquals(GhosttyOscProtocol.ParseStatus.OK, unpadded.status);
		assertEquals("c", unpadded.value.selection);
		assertEquals("Hello", unpadded.value.text);

		GhosttyOscProtocol.Result<TerminalClipboardRequest> read = parseClipboard("52;c;?",
				GhosttyOscProtocol.Terminator.ST, null);
		assertEquals(GhosttyOscProtocol.ParseStatus.OK, read.status);
		assertEquals(TerminalClipboardRequest.Kind.READ, read.value.kind);
		assertEquals("c", read.value.selection);
		assertTrue(Arrays.equals(bytes("\033]52;c;\033\\"), read.value.emptyReadReply()));
		GhosttyOscProtocol.Result<TerminalClipboardRequest> readBel = parseClipboard("52;c;?",
				GhosttyOscProtocol.Terminator.BEL, null);
		assertTrue(Arrays.equals(bytes("\033]52;c;\007"), readBel.value.emptyReadReply()));

		GhosttyOscProtocol.Result<TerminalClipboardRequest> clear = parseClipboard("52;c;",
				GhosttyOscProtocol.Terminator.BEL, null);
		assertEquals(GhosttyOscProtocol.ParseStatus.OK, clear.status);
		assertEquals(TerminalClipboardRequest.Kind.CLEAR, clear.value.kind);
		assertNull(clear.value.text);
		assertEquals(0, clear.value.decodedByteLength);
	}

	public void testClipboardSelectionTargetPolicy() {
		assertEquals(GhosttyOscProtocol.ParseStatus.IGNORED,
				parseClipboard("52;p;SGVsbG8=", GhosttyOscProtocol.Terminator.BEL, null).status);
		assertEquals(GhosttyOscProtocol.ParseStatus.IGNORED,
				parseClipboard("52;cp;SGVsbG8=", GhosttyOscProtocol.Terminator.BEL, null).status);
		assertEquals(GhosttyOscProtocol.ParseStatus.IGNORED,
				parseClipboard("52;s;?", GhosttyOscProtocol.Terminator.BEL, null).status);
		assertEquals(GhosttyOscProtocol.ParseStatus.IGNORED,
				parseClipboard("52;c;SGVsbG8=", GhosttyOscProtocol.Terminator.BEL, "p").status);
		assertEquals(GhosttyOscProtocol.ParseStatus.IGNORED,
				parseClipboard("52;;SGVsbG8=", GhosttyOscProtocol.Terminator.BEL, "p").status);
		assertEquals(GhosttyOscProtocol.ParseStatus.OK,
				parseClipboard("52;p;SGVsbG8=", GhosttyOscProtocol.Terminator.BEL, "cp").status);
		assertEquals(GhosttyOscProtocol.ParseStatus.MALFORMED,
				parseClipboard("52;!;SGVsbG8=", GhosttyOscProtocol.Terminator.BEL, null).status);
		assertEquals(GhosttyOscProtocol.ParseStatus.MALFORMED,
				parseClipboard("52;ccccccccc;SGVsbG8=", GhosttyOscProtocol.Terminator.BEL, null).status);
	}

	public void testClipboardMalformedBase64AndSizeLimits() {
		String[] malformed = {"52;c;SGVsbG8==", "52;c;SGVsbG8===", "52;c;SGVs bG8=", "52;c;SGVsbG8-",
				"52;c;A", "52;c;AB==", "52;c;//8=", "52;c;??", "52;c", "52", "53;c;SGVsbG8="};
		for (String payload : malformed) {
			assertEquals(payload, GhosttyOscProtocol.ParseStatus.MALFORMED,
					parseClipboard(payload, GhosttyOscProtocol.Terminator.BEL, null).status);
		}
		assertEquals(GhosttyOscProtocol.ParseStatus.MALFORMED,
				parseClipboard("52;c;SGVsbG8=", null, null).status);

		String maxText = repeat('a', GhosttyOscProtocol.MAX_CLIPBOARD_DECODED_BYTES);
		String maxEncoded = base64(bytes(maxText));
		assertEquals(GhosttyOscProtocol.MAX_CLIPBOARD_ENCODED_BYTES, maxEncoded.length());
		GhosttyOscProtocol.Result<TerminalClipboardRequest> max = parseClipboard("52;c;" + maxEncoded,
				GhosttyOscProtocol.Terminator.BEL, null);
		assertEquals(GhosttyOscProtocol.ParseStatus.OK, max.status);
		assertEquals(GhosttyOscProtocol.MAX_CLIPBOARD_DECODED_BYTES, max.value.decodedByteLength);

		String overDecoded = base64(bytes(repeat('a', GhosttyOscProtocol.MAX_CLIPBOARD_DECODED_BYTES + 1)));
		assertEquals(GhosttyOscProtocol.ParseStatus.OVERSIZE,
				parseClipboard("52;c;" + overDecoded, GhosttyOscProtocol.Terminator.BEL, null).status);
		assertEquals(GhosttyOscProtocol.ParseStatus.OVERSIZE,
				parseClipboard("52;c;" + repeat('A', GhosttyOscProtocol.MAX_CLIPBOARD_ENCODED_BYTES + 1),
						GhosttyOscProtocol.Terminator.BEL, null).status);
	}

	public void testEncodesClipboardReplies() {
		TerminalClipboardRequest belRead = parseClipboard("52;c;?",
				GhosttyOscProtocol.Terminator.BEL, null).value;
		TerminalClipboardRequest stRead = parseClipboard("52;c;?",
				GhosttyOscProtocol.Terminator.ST, null).value;
		assertTrue(Arrays.equals(bytes("\033]52;c;\007"), belRead.readReply(null)));
		assertTrue(Arrays.equals(bytes("\033]52;c;\007"), belRead.readReply("")));
		assertTrue(Arrays.equals(bytes("\033]52;c;SGVsbG8=\007"), belRead.readReply("Hello")));
		assertTrue(Arrays.equals(bytes("\033]52;c;SGVsbG8=\033\\"), stRead.readReply("Hello")));
		byte[] unicode = bytes("é");
		assertTrue(Arrays.equals(bytes("\033]52;c;" + base64(unicode) + "\007"),
				belRead.readReply("é")));
		String maxText = repeat('a', GhosttyOscProtocol.MAX_CLIPBOARD_READ_TEXT_BYTES);
		byte[] maxReply = belRead.readReply(maxText);
		assertTrue(Arrays.equals(bytes("\033]52;c;" + base64(bytes(maxText)) + "\007"), maxReply));
		assertTrue(maxReply.length <= TerminalSession.OUTBOUND_STAGE_LIMIT);
		assertTrue(stRead.readReply(maxText).length <= TerminalSession.OUTBOUND_STAGE_LIMIT);
		assertTrue(Arrays.equals(bytes("\033]52;c;\007"),
				belRead.readReply(repeat('a', GhosttyOscProtocol.MAX_CLIPBOARD_READ_TEXT_BYTES + 1))));
		assertTrue(Arrays.equals(bytes("\033]52;c;\033\\"),
				stRead.readReply(repeat('a', GhosttyOscProtocol.MAX_CLIPBOARD_READ_TEXT_BYTES + 1))));
		String multiByte = repeat('\u00e9', GhosttyOscProtocol.MAX_CLIPBOARD_READ_TEXT_BYTES / 2 + 1);
		assertTrue(multiByte.length() <= GhosttyOscProtocol.MAX_CLIPBOARD_READ_TEXT_BYTES);
		assertTrue(bytes(multiByte).length > GhosttyOscProtocol.MAX_CLIPBOARD_READ_TEXT_BYTES);
		assertTrue(Arrays.equals(bytes("\033]52;c;\007"), belRead.readReply(multiByte)));
		assertTrue(Arrays.equals(bytes("\033]52;c;\007"),
				belRead.readReply(repeat('a', GhosttyOscProtocol.MAX_CLIPBOARD_READ_TEXT_BYTES * 8))));
		try {
			new TerminalClipboardRequest("c", TerminalClipboardRequest.Kind.READ, null)
					.readReply("x");
			// A default-constructed request is BEL-terminated and encodable.
		} catch (IllegalArgumentException unexpected) {
			fail("default clipboard request should encode with BEL");
		}
		TerminalClipboardRequest defaultRequest = new TerminalClipboardRequest(
				"c", TerminalClipboardRequest.Kind.WRITE, "Hello");
		assertEquals(GhosttyOscProtocol.Terminator.BEL, defaultRequest.terminator);
		assertEquals("Hello", defaultRequest.text);
		assertEquals(GhosttyOscProtocol.MAX_CLIPBOARD_READ_TEXT_BYTES,
				TerminalClipboardRequest.MAX_READ_REPLY_TEXT_BYTES);
	}

	public void testSliceBoundsAndOffsetParsing() {
		byte[] source = concat(bytes("prefix"), bytes("99;d=1:p=title;Hi"), bytes("suffix"));
		int offset = 6;
		int length = 17;
		GhosttyOscProtocol.Result<GhosttyOscProtocol.NotificationChunk> result =
				GhosttyOscProtocol.parseNotification(source, offset, length);
		assertEquals(GhosttyOscProtocol.ParseStatus.OK, result.status);
		assertEquals("Hi", result.value.text);
		assertEquals(GhosttyOscProtocol.ParseStatus.MALFORMED,
				GhosttyOscProtocol.parseNotification(source, -1, length).status);
		assertEquals(GhosttyOscProtocol.ParseStatus.MALFORMED,
				GhosttyOscProtocol.parseNotification(source, source.length, 1).status);
		assertEquals(GhosttyOscProtocol.ParseStatus.MALFORMED,
				GhosttyOscProtocol.parseNotification(null, 0, 0).status);
	}

}
