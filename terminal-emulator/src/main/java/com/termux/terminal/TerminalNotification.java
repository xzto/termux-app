package com.termux.terminal;

/** Bounded, sanitized desktop notification assembled from OSC 99 chunks. */
final class TerminalNotification {

	enum Urgency { LOW, NORMAL, CRITICAL }

	final String id;
	final String occurrenceId;
	final String title;
	final String body;
	final Urgency urgency;

	TerminalNotification(String id, String occurrenceId, String title, String body, Urgency urgency) {
		this.id = id == null ? "" : id;
		this.occurrenceId = occurrenceId == null ? "" : occurrenceId;
		this.title = title == null ? "" : title;
		this.body = body == null ? "" : body;
		this.urgency = urgency == null ? Urgency.NORMAL : urgency;
	}

	boolean isEmpty() {
		return title.isEmpty() && body.isEmpty();
	}

}
