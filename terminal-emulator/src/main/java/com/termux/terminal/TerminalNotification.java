package com.termux.terminal;

/** Bounded, sanitized desktop notification assembled from OSC 9/777, OSC 99 or native payloads. */
public final class TerminalNotification {

	public enum Urgency { LOW, NORMAL, CRITICAL }

	static final int MAX_ID_CHARS = GhosttyOscProtocol.MAX_NOTIFICATION_ID_BYTES;

	public final String id;
	public final String occurrenceId;
	public final String title;
	public final String body;
	public final Urgency urgency;
	public final boolean close;

	public TerminalNotification(String id, String occurrenceId, String title, String body, Urgency urgency) {
		this(id, occurrenceId, title, body, urgency, false);
	}

	public TerminalNotification(String id, String occurrenceId, String title, String body, Urgency urgency,
			boolean close) {
		this.id = truncate(sanitize(id, true), MAX_ID_CHARS);
		this.occurrenceId = truncate(sanitize(occurrenceId, true), MAX_ID_CHARS);
		this.title = truncate(sanitize(title, true), GhosttyOscProtocol.NotificationAssembler.MAX_TITLE_CHARS);
		this.body = truncate(sanitize(body, false), GhosttyOscProtocol.NotificationAssembler.MAX_BODY_CHARS);
		this.urgency = urgency == null ? Urgency.NORMAL : urgency;
		this.close = close;
	}

	public boolean isEmpty() {
		return title.isEmpty() && body.isEmpty();
	}

	private static String sanitize(String value, boolean singleLine) {
		return GhosttyOscProtocol.sanitizeText(value == null ? "" : value, singleLine);
	}

	private static String truncate(String value, int maxChars) {
		if (value.length() <= maxChars) return value;
		int end = maxChars;
		if (end > 0 && Character.isHighSurrogate(value.charAt(end - 1))) end--;
		return value.substring(0, end);
	}

}
