package com.termux.terminal;

import java.nio.charset.StandardCharsets;

/** Strictly parsed OSC 52 clipboard request. Raw content excludes the OSC introducer and terminator. */
final class TerminalClipboardRequest {

	enum Kind { READ, CLEAR, WRITE }

	final String selection;
	final Kind kind;
	final String text;
	final int decodedByteLength;
	final GhosttyOscProtocol.Terminator terminator;

	TerminalClipboardRequest(String selection, Kind kind, String text, GhosttyOscProtocol.Terminator terminator) {
		this.selection = selection;
		this.kind = kind;
		this.text = text;
		this.terminator = terminator;
		this.decodedByteLength = text == null ? 0 : text.getBytes(StandardCharsets.UTF_8).length;
	}

	byte[] emptyReadReply() {
		return GhosttyOscProtocol.encodeEmptyClipboardReply(selection, terminator);
	}

}
