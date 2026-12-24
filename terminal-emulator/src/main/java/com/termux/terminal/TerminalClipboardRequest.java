package com.termux.terminal;

import java.nio.charset.StandardCharsets;

/** Strictly parsed OSC 52 clipboard request. Raw content excludes the OSC introducer and terminator. */
public final class TerminalClipboardRequest {

	public enum Kind { READ, CLEAR, WRITE }

	/** Maximum UTF-8 bytes and conservative UTF-16 char bound for a non-empty read reply. */
	public static final int MAX_READ_REPLY_TEXT_BYTES = GhosttyOscProtocol.MAX_CLIPBOARD_READ_TEXT_BYTES;

	public final String selection;
	public final Kind kind;
	public final String text;
	final int decodedByteLength;
	final GhosttyOscProtocol.Terminator terminator;

	TerminalClipboardRequest(String selection, Kind kind, String text, GhosttyOscProtocol.Terminator terminator) {
		this.selection = selection;
		this.kind = kind;
		this.text = text;
		this.terminator = terminator;
		this.decodedByteLength = text == null ? 0 : text.getBytes(StandardCharsets.UTF_8).length;
	}

	/** Default BEL-terminated request for client-side tests and prompts; parsed requests keep their terminator. */
	public TerminalClipboardRequest(String selection, Kind kind, String text) {
		this(selection, kind, text, GhosttyOscProtocol.Terminator.BEL);
	}

	byte[] emptyReadReply() {
		return GhosttyOscProtocol.encodeEmptyClipboardReply(selection, terminator);
	}

	/** Encodes an OSC 52 read reply; oversized or null clipboard text replies empty. */
	byte[] readReply(String clipboardText) {
		return GhosttyOscProtocol.encodeClipboardReply(selection, clipboardText, terminator);
	}

}
