package com.termux.terminal;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;

/** Per-session opt-in policy for notifications and clipboard requests with bounded state. */
final class TerminalProtocolPolicy {

	static final int NOTIFICATION_BURST = 2;
	static final long NOTIFICATION_REFILL_PERIOD_MS = 2000L;
	static final int MAX_RECENT_NOTIFICATION_KEYS = 8;
	static final int MAX_PENDING_CLIPBOARD_REQUESTS = 4;
	static final int MAX_PENDING_CLIPBOARD_BYTES = 128 * 1024;
	static final int CLIPBOARD_READ_BURST = 2;
	static final long CLIPBOARD_READ_REFILL_PERIOD_MS = 1000L;

	enum NotificationDecision {
		ALLOWED,
		DENIED_DISABLED,
		DENIED_EMPTY,
		DENIED_DUPLICATE,
		SUPPRESSED_OCCASION,
		DENIED_RATE_LIMITED
	}

	enum ClipboardAction {
		READ_ALLOWED,
		EMPTY_READ_REPLY,
		WRITE_ALLOWED,
		WRITE_DENIED_DISABLED,
		WRITE_DENIED_QUEUE_FULL,
		WRITE_REQUIRES_CONFIRMATION
	}

	static final class ClipboardDecision {
		final ClipboardAction action;
		final long pendingRequestId;
		final byte[] replyBytes;
		final boolean rateLimited;

		ClipboardDecision(ClipboardAction action, long pendingRequestId, byte[] replyBytes) {
			this(action, pendingRequestId, replyBytes, false);
		}

		ClipboardDecision(ClipboardAction action, long pendingRequestId, byte[] replyBytes,
				boolean rateLimited) {
			this.action = action;
			this.pendingRequestId = pendingRequestId;
			this.replyBytes = replyBytes;
			this.rateLimited = rateLimited;
		}
	}

	private boolean notificationsEnabled;
	private boolean clipboardReadsEnabled;
	private boolean clipboardWritesEnabled;
	private boolean clipboardWritesAlwaysAllowed;
	private String allowedClipboardSelections = GhosttyOscProtocol.DEFAULT_CLIPBOARD_SELECTION;

	private int notificationTokens = NOTIFICATION_BURST;
	private boolean notificationBucketStarted;
	private long notificationLastRefillMs;
	private final ArrayDeque<String> recentNotificationKeys = new ArrayDeque<>(MAX_RECENT_NOTIFICATION_KEYS);

	private final LinkedHashMap<Long, TerminalClipboardRequest> pendingClipboardRequests = new LinkedHashMap<>();
	private long nextPendingRequestId = 1L;
	private int pendingClipboardBytes;
	private int clipboardReadTokens = CLIPBOARD_READ_BURST;
	private boolean clipboardReadBucketStarted;
	private long clipboardReadLastRefillMs;

	void setNotificationsEnabled(boolean enabled) {
		notificationsEnabled = enabled;
	}

	boolean isNotificationsEnabled() {
		return notificationsEnabled;
	}

	void setClipboardReadsEnabled(boolean enabled) {
		clipboardReadsEnabled = enabled;
	}

	void setClipboardWritesEnabled(boolean enabled) {
		clipboardWritesEnabled = enabled;
		if (!enabled) cancelAllPendingClipboardRequests();
	}

	boolean isClipboardReadsEnabled() {
		return clipboardReadsEnabled;
	}

	boolean isClipboardWritesEnabled() {
		return clipboardWritesEnabled;
	}

	boolean isClipboardWritesAlwaysAllowed() {
		return clipboardWritesAlwaysAllowed;
	}

	void setClipboardWritesAlwaysAllowed(boolean alwaysAllowed) {
		clipboardWritesAlwaysAllowed = alwaysAllowed;
	}

	boolean isClipboardSelectionAllowed(String selection) {
		return selection != null && selection.length() == 1
			&& allowedClipboardSelections.indexOf(selection.charAt(0)) >= 0;
	}

	void setClipboardAllowedSelections(String allowedSelections) {
		if (allowedSelections == null) throw new IllegalArgumentException("allowedSelections");
		if (allowedSelections.length() > GhosttyOscProtocol.MAX_CLIPBOARD_SELECTION_BYTES)
			throw new IllegalArgumentException("allowedSelections");
		for (int i = 0; i < allowedSelections.length(); i++) {
			char c = allowedSelections.charAt(i);
			boolean alnum = (c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
			if (!alnum) throw new IllegalArgumentException("allowedSelections");
		}
		allowedClipboardSelections = allowedSelections;
	}

	GhosttyOscProtocol.Result<TerminalClipboardRequest> parseClipboardRequest(byte[] content, int offset,
			int length, GhosttyOscProtocol.Terminator terminator) {
		return GhosttyOscProtocol.parseClipboard(content, offset, length, terminator, allowedClipboardSelections);
	}

	NotificationDecision decideNotification(TerminalNotification notification, boolean focused, boolean visible,
			long nowMillis) {
		if (notification == null) return NotificationDecision.DENIED_EMPTY;
		if (notification.close) return NotificationDecision.ALLOWED;
		if (!notificationsEnabled) return NotificationDecision.DENIED_DISABLED;
		if (notification.isEmpty()) return NotificationDecision.DENIED_EMPTY;
		String dedupeKey = notification.occurrenceId.isEmpty() ? null
				: notification.id + '\0' + notification.occurrenceId;
		if (dedupeKey != null && recentNotificationKeys.contains(dedupeKey))
			return NotificationDecision.DENIED_DUPLICATE;
		if (!occasionAllowsNotification(notification.occasion, focused, visible))
			return NotificationDecision.SUPPRESSED_OCCASION;
		if (!takeNotificationToken(nowMillis)) return NotificationDecision.DENIED_RATE_LIMITED;
		if (dedupeKey != null) {
			if (recentNotificationKeys.size() >= MAX_RECENT_NOTIFICATION_KEYS)
				recentNotificationKeys.removeFirst();
			recentNotificationKeys.addLast(dedupeKey);
		}
		return NotificationDecision.ALLOWED;
	}

	private static boolean occasionAllowsNotification(TerminalNotification.Occasion occasion,
			boolean focused, boolean visible) {
		if (occasion == null) return true;
		switch (occasion) {
			case UNFOCUSED:
				return !focused;
			case INVISIBLE:
				return !focused && !visible;
			case ALWAYS:
			default:
				return true;
		}
	}

	ClipboardDecision evaluateClipboardRequest(TerminalClipboardRequest request) {
		return evaluateClipboardRequest(request, System.nanoTime() / 1_000_000L);
	}

	ClipboardDecision evaluateClipboardRequest(TerminalClipboardRequest request, long nowMillis) {
		if (request == null) throw new IllegalArgumentException("request");
		switch (request.kind) {
			case READ:
				if (!clipboardReadsEnabled)
					return new ClipboardDecision(ClipboardAction.EMPTY_READ_REPLY, -1L,
						request.emptyReadReply());
				if (!takeClipboardReadToken(nowMillis))
					return new ClipboardDecision(ClipboardAction.EMPTY_READ_REPLY, -1L,
						request.emptyReadReply(), true);
				return new ClipboardDecision(ClipboardAction.READ_ALLOWED, -1L, null);
			case CLEAR:
			case WRITE:
				if (!clipboardWritesEnabled)
					return new ClipboardDecision(ClipboardAction.WRITE_DENIED_DISABLED, -1L, null);
				if (clipboardWritesAlwaysAllowed)
					return new ClipboardDecision(ClipboardAction.WRITE_ALLOWED, -1L, null);
				if (pendingClipboardRequests.size() >= MAX_PENDING_CLIPBOARD_REQUESTS
						|| (long) pendingClipboardBytes + request.decodedByteLength > MAX_PENDING_CLIPBOARD_BYTES)
					return new ClipboardDecision(ClipboardAction.WRITE_DENIED_QUEUE_FULL, -1L, null);
				long id = nextPendingRequestId++;
				pendingClipboardRequests.put(id, request);
				pendingClipboardBytes += request.decodedByteLength;
				return new ClipboardDecision(ClipboardAction.WRITE_REQUIRES_CONFIRMATION, id, null);
			default:
				throw new IllegalArgumentException("request.kind");
		}
	}

	/** Returns and removes the pending write only when the user has explicitly confirmed it. */
	TerminalClipboardRequest confirmPendingClipboardWrite(long pendingRequestId) {
		TerminalClipboardRequest request = pendingClipboardRequests.remove(pendingRequestId);
		if (request != null) pendingClipboardBytes -= request.decodedByteLength;
		return request;
	}

	boolean cancelPendingClipboardWrite(long pendingRequestId) {
		TerminalClipboardRequest request = pendingClipboardRequests.remove(pendingRequestId);
		if (request == null) return false;
		pendingClipboardBytes -= request.decodedByteLength;
		return true;
	}

	void cancelAllPendingClipboardRequests() {
		pendingClipboardRequests.clear();
		pendingClipboardBytes = 0;
	}

	int pendingClipboardRequestCount() {
		return pendingClipboardRequests.size();
	}

	int pendingClipboardBytes() {
		return pendingClipboardBytes;
	}

	private boolean takeClipboardReadToken(long nowMillis) {
		if (!clipboardReadBucketStarted) {
			clipboardReadBucketStarted = true;
			clipboardReadLastRefillMs = nowMillis;
		} else if (nowMillis < clipboardReadLastRefillMs) {
			clipboardReadLastRefillMs = nowMillis;
		} else {
			long elapsed = nowMillis - clipboardReadLastRefillMs;
			if (elapsed >= CLIPBOARD_READ_REFILL_PERIOD_MS) {
				long gained = elapsed / CLIPBOARD_READ_REFILL_PERIOD_MS;
				int room = CLIPBOARD_READ_BURST - clipboardReadTokens;
				if (gained >= room) {
					clipboardReadTokens = CLIPBOARD_READ_BURST;
					clipboardReadLastRefillMs = nowMillis;
				} else {
					clipboardReadTokens += (int) gained;
					clipboardReadLastRefillMs += gained * CLIPBOARD_READ_REFILL_PERIOD_MS;
				}
			}
		}
		if (clipboardReadTokens <= 0) return false;
		clipboardReadTokens--;
		return true;
	}

	private boolean takeNotificationToken(long nowMillis) {
		if (!notificationBucketStarted) {
			notificationBucketStarted = true;
			notificationLastRefillMs = nowMillis;
		} else if (nowMillis < notificationLastRefillMs) {
			notificationLastRefillMs = nowMillis;
		} else {
			long elapsed = nowMillis - notificationLastRefillMs;
			if (elapsed >= NOTIFICATION_REFILL_PERIOD_MS) {
				long gained = elapsed / NOTIFICATION_REFILL_PERIOD_MS;
				int room = NOTIFICATION_BURST - notificationTokens;
				if (gained >= room) {
					notificationTokens = NOTIFICATION_BURST;
					notificationLastRefillMs = nowMillis;
				} else {
					notificationTokens += (int) gained;
					notificationLastRefillMs += gained * NOTIFICATION_REFILL_PERIOD_MS;
				}
			}
		}
		if (notificationTokens <= 0) return false;
		notificationTokens--;
		return true;
	}

}
