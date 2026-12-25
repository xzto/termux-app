package com.termux.terminal;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import junit.framework.TestCase;

public class TerminalProtocolPolicyTest extends TestCase {

	private static TerminalNotification notification(String title, String body) {
		return new TerminalNotification("n1", "", title, body, TerminalNotification.Urgency.NORMAL);
	}

	private static TerminalNotification notification(String title, String body,
			TerminalNotification.Occasion occasion) {
		return new TerminalNotification("n1", "", title, body, TerminalNotification.Urgency.NORMAL, occasion);
	}

	private static TerminalNotification parseNotification(String content) {
		byte[] data = content.getBytes(StandardCharsets.UTF_8);
		GhosttyOscProtocol.Result<GhosttyOscProtocol.NotificationChunk> parsed =
				GhosttyOscProtocol.parseNotification(data, 0, data.length);
		assertEquals(GhosttyOscProtocol.ParseStatus.OK, parsed.status);
		TerminalNotification notification =
				new GhosttyOscProtocol.NotificationAssembler().add(parsed.value);
		assertNotNull(notification);
		return notification;
	}

	private static TerminalClipboardRequest clipboard(String content, GhosttyOscProtocol.Terminator terminator) {
		byte[] data = content.getBytes(StandardCharsets.UTF_8);
		GhosttyOscProtocol.Result<TerminalClipboardRequest> result =
				GhosttyOscProtocol.parseClipboard(data, 0, data.length, terminator, "c");
		assertEquals(GhosttyOscProtocol.ParseStatus.OK, result.status);
		return result.value;
	}

	private static String repeat(char c, int count) {
		char[] chars = new char[count];
		Arrays.fill(chars, c);
		return new String(chars);
	}

	public void testNotificationsDisabledByDefaultAndEmptyDenied() {
		TerminalProtocolPolicy policy = new TerminalProtocolPolicy();
		assertFalse(policy.isNotificationsEnabled());
		assertEquals(TerminalProtocolPolicy.NotificationDecision.DENIED_DISABLED,
				policy.decideNotification(notification("T", "B"), false, false, 0L));

		policy.setNotificationsEnabled(true);
		assertEquals(TerminalProtocolPolicy.NotificationDecision.DENIED_EMPTY,
				policy.decideNotification(notification("", ""), false, false, 0L));
		assertEquals(TerminalProtocolPolicy.NotificationDecision.ALLOWED,
				policy.decideNotification(notification("T", "B"), false, false, 0L));
	}

	public void testNotificationOccasionsFocusVisibilityAndRateLimit() {
		TerminalProtocolPolicy policy = new TerminalProtocolPolicy();
		policy.setNotificationsEnabled(true);
		TerminalNotification always = notification("Title", "Body");
		TerminalNotification unfocused = notification("Title", "Body",
			TerminalNotification.Occasion.UNFOCUSED);
		TerminalNotification invisible = notification("Title", "Body",
			TerminalNotification.Occasion.INVISIBLE);

		for (int i = 0; i < 5; i++) {
			assertEquals(TerminalProtocolPolicy.NotificationDecision.SUPPRESSED_OCCASION,
					policy.decideNotification(unfocused, true, false, 0L));
			assertEquals(TerminalProtocolPolicy.NotificationDecision.SUPPRESSED_OCCASION,
					policy.decideNotification(unfocused, true, true, 0L));
			assertEquals(TerminalProtocolPolicy.NotificationDecision.SUPPRESSED_OCCASION,
					policy.decideNotification(invisible, true, true, 0L));
			assertEquals(TerminalProtocolPolicy.NotificationDecision.SUPPRESSED_OCCASION,
					policy.decideNotification(invisible, true, false, 0L));
			assertEquals(TerminalProtocolPolicy.NotificationDecision.SUPPRESSED_OCCASION,
					policy.decideNotification(invisible, false, true, 0L));
		}
		assertEquals(TerminalProtocolPolicy.NotificationDecision.ALLOWED,
				policy.decideNotification(unfocused, false, true, 1000L));
		assertEquals(TerminalProtocolPolicy.NotificationDecision.ALLOWED,
				policy.decideNotification(invisible, false, false, 1000L));
		assertEquals(TerminalProtocolPolicy.NotificationDecision.DENIED_RATE_LIMITED,
				policy.decideNotification(always, true, true, 1000L));
		assertEquals(TerminalProtocolPolicy.NotificationDecision.DENIED_RATE_LIMITED,
				policy.decideNotification(always, true, true, 2999L));
		assertEquals(TerminalProtocolPolicy.NotificationDecision.ALLOWED,
				policy.decideNotification(always, true, true, 3000L));
		assertEquals(TerminalProtocolPolicy.NotificationDecision.DENIED_RATE_LIMITED,
				policy.decideNotification(always, true, true, 4999L));
		assertEquals(TerminalProtocolPolicy.NotificationDecision.ALLOWED,
				policy.decideNotification(always, true, true, 5000L));
	}

	public void testNotificationInvisibleOccasionAndRefillCap() {
		TerminalProtocolPolicy policy = new TerminalProtocolPolicy();
		policy.setNotificationsEnabled(true);
		TerminalNotification n = notification("Title", "Body",
			TerminalNotification.Occasion.INVISIBLE);

		assertEquals(TerminalProtocolPolicy.NotificationDecision.ALLOWED,
				policy.decideNotification(n, false, false, 100000L));
		assertEquals(TerminalProtocolPolicy.NotificationDecision.ALLOWED,
				policy.decideNotification(n, false, false, 100000L));
		assertEquals(TerminalProtocolPolicy.NotificationDecision.DENIED_RATE_LIMITED,
				policy.decideNotification(n, false, false, 100000L));
		assertEquals(TerminalProtocolPolicy.NotificationDecision.ALLOWED,
				policy.decideNotification(n, false, false, 200000L));
		assertEquals(TerminalProtocolPolicy.NotificationDecision.ALLOWED,
				policy.decideNotification(n, false, false, 200000L));
		assertEquals(TerminalProtocolPolicy.NotificationDecision.DENIED_RATE_LIMITED,
				policy.decideNotification(n, false, false, 200000L));
	}

	public void testNotificationBackwardsTimeDoesNotGrantTokens() {
		TerminalProtocolPolicy policy = new TerminalProtocolPolicy();
		policy.setNotificationsEnabled(true);
		TerminalNotification n = notification("Title", "Body");

		assertEquals(TerminalProtocolPolicy.NotificationDecision.ALLOWED,
				policy.decideNotification(n, false, true, 1000L));
		assertEquals(TerminalProtocolPolicy.NotificationDecision.ALLOWED,
				policy.decideNotification(n, false, true, 1000L));
		assertEquals(TerminalProtocolPolicy.NotificationDecision.DENIED_RATE_LIMITED,
				policy.decideNotification(n, false, true, 500L));
		assertEquals(TerminalProtocolPolicy.NotificationDecision.DENIED_RATE_LIMITED,
				policy.decideNotification(n, false, true, 1000L));
		assertEquals(TerminalProtocolPolicy.NotificationDecision.ALLOWED,
				policy.decideNotification(n, false, true, 2500L));
	}

	public void testLegacyOccurrenceIdDeduplicatesParsedNotifications() {
		TerminalProtocolPolicy policy = new TerminalProtocolPolicy();
		policy.setNotificationsEnabled(true);
		TerminalNotification first = parseNotification("99;i=n1:o=occ1:d=1:p=title;Alert");
		assertEquals("n1", first.id);
		assertEquals("occ1", first.occurrenceId);
		assertEquals(TerminalNotification.Occasion.ALWAYS, first.occasion);
		assertEquals(TerminalProtocolPolicy.NotificationDecision.ALLOWED,
				policy.decideNotification(first, true, true, 1000L));
		assertEquals(TerminalProtocolPolicy.NotificationDecision.DENIED_DUPLICATE,
				policy.decideNotification(first, true, true, 1000L));
		TerminalNotification next = parseNotification("99;i=n1:o=occ2:d=1:p=title;Alert");
		assertEquals(TerminalProtocolPolicy.NotificationDecision.ALLOWED,
				policy.decideNotification(next, true, true, 1000L));
	}

	public void testNotificationDuplicateAndCloseDecisions() {
		TerminalProtocolPolicy policy = new TerminalProtocolPolicy();
		TerminalNotification close = new TerminalNotification("n1", "", "", "",
			TerminalNotification.Urgency.NORMAL, true);
		assertEquals(TerminalProtocolPolicy.NotificationDecision.ALLOWED,
			policy.decideNotification(close, false, false, 0L));

		policy.setNotificationsEnabled(true);
		TerminalNotification first = new TerminalNotification("n1", "o1", "Title", "Body",
			TerminalNotification.Urgency.NORMAL);
		assertEquals(TerminalProtocolPolicy.NotificationDecision.ALLOWED,
			policy.decideNotification(first, false, true, 1000L));
		assertEquals(TerminalProtocolPolicy.NotificationDecision.DENIED_DUPLICATE,
			policy.decideNotification(first, false, true, 1000L));
		TerminalNotification second = new TerminalNotification("n1", "o2", "Title", "Body",
			TerminalNotification.Urgency.NORMAL);
		assertEquals(TerminalProtocolPolicy.NotificationDecision.ALLOWED,
			policy.decideNotification(second, false, true, 1000L));

		assertEquals(TerminalProtocolPolicy.NotificationDecision.ALLOWED,
			policy.decideNotification(close, true, true, 1000L));
		TerminalNotification occasionedClose = new TerminalNotification("n1", "", "", "",
			TerminalNotification.Urgency.NORMAL, TerminalNotification.Occasion.INVISIBLE, true);
		assertEquals(TerminalProtocolPolicy.NotificationDecision.ALLOWED,
			policy.decideNotification(occasionedClose, true, true, 1000L));
		assertEquals(TerminalProtocolPolicy.NotificationDecision.DENIED_RATE_LIMITED,
			policy.decideNotification(new TerminalNotification("n1", "", "Third", "Body",
				TerminalNotification.Urgency.NORMAL), false, true, 1000L));

		TerminalProtocolPolicy bounded = new TerminalProtocolPolicy();
		bounded.setNotificationsEnabled(true);
		for (int i = 0; i <= TerminalProtocolPolicy.MAX_RECENT_NOTIFICATION_KEYS; i++) {
			TerminalNotification occurrence = new TerminalNotification("n1", "occ" + i, "T", "B",
				TerminalNotification.Urgency.NORMAL);
			assertEquals(TerminalProtocolPolicy.NotificationDecision.ALLOWED,
				bounded.decideNotification(occurrence, false, true, (long) i * 3000L));
		}
		TerminalNotification evicted = new TerminalNotification("n1", "occ0", "T", "B",
			TerminalNotification.Urgency.NORMAL);
		assertEquals(TerminalProtocolPolicy.NotificationDecision.ALLOWED,
			bounded.decideNotification(evicted, false, true, 1000000L));
		TerminalNotification stillRecent = new TerminalNotification("n1", "occ7", "T", "B",
			TerminalNotification.Urgency.NORMAL);
		assertEquals(TerminalProtocolPolicy.NotificationDecision.DENIED_DUPLICATE,
			bounded.decideNotification(stillRecent, false, true, 1000000L));
	}

	public void testClipboardDefaultsDenyReadsAndWritesWithEmptyReadReply() {
		TerminalProtocolPolicy policy = new TerminalProtocolPolicy();
		TerminalClipboardRequest read = clipboard("52;c;?", GhosttyOscProtocol.Terminator.ST);
		TerminalProtocolPolicy.ClipboardDecision readDecision = policy.evaluateClipboardRequest(read);
		assertEquals(TerminalProtocolPolicy.ClipboardAction.EMPTY_READ_REPLY, readDecision.action);
		assertEquals(-1L, readDecision.pendingRequestId);
		assertTrue(Arrays.equals(read.emptyReadReply(), readDecision.replyBytes));

		TerminalProtocolPolicy.ClipboardDecision writeDecision =
				policy.evaluateClipboardRequest(clipboard("52;c;SGVsbG8=", GhosttyOscProtocol.Terminator.BEL));
		assertEquals(TerminalProtocolPolicy.ClipboardAction.WRITE_DENIED_DISABLED, writeDecision.action);
		TerminalProtocolPolicy.ClipboardDecision clearDecision =
				policy.evaluateClipboardRequest(clipboard("52;c;", GhosttyOscProtocol.Terminator.BEL));
		assertEquals(TerminalProtocolPolicy.ClipboardAction.WRITE_DENIED_DISABLED, clearDecision.action);
		assertEquals(0, policy.pendingClipboardRequestCount());

		policy.setClipboardReadsEnabled(true);
		TerminalProtocolPolicy.ClipboardDecision allowedRead = policy.evaluateClipboardRequest(read);
		assertEquals(TerminalProtocolPolicy.ClipboardAction.READ_ALLOWED, allowedRead.action);
		assertNull(allowedRead.replyBytes);
	}

	public void testClipboardReadRateLimitFailsClosedToEmptyReply() {
		TerminalProtocolPolicy policy = new TerminalProtocolPolicy();
		policy.setClipboardReadsEnabled(true);
		TerminalClipboardRequest read = clipboard("52;c;?", GhosttyOscProtocol.Terminator.ST);

		assertEquals(TerminalProtocolPolicy.ClipboardAction.READ_ALLOWED,
				policy.evaluateClipboardRequest(read, 1000L).action);
		assertEquals(TerminalProtocolPolicy.ClipboardAction.READ_ALLOWED,
				policy.evaluateClipboardRequest(read, 1000L).action);
		TerminalProtocolPolicy.ClipboardDecision limited =
				policy.evaluateClipboardRequest(read, 1000L);
		assertEquals(TerminalProtocolPolicy.ClipboardAction.EMPTY_READ_REPLY, limited.action);
		assertTrue(Arrays.equals(read.emptyReadReply(), limited.replyBytes));
		assertEquals(TerminalProtocolPolicy.ClipboardAction.EMPTY_READ_REPLY,
				policy.evaluateClipboardRequest(read, 1999L).action);
		assertEquals(TerminalProtocolPolicy.ClipboardAction.READ_ALLOWED,
				policy.evaluateClipboardRequest(read, 2000L).action);
		assertEquals(TerminalProtocolPolicy.ClipboardAction.EMPTY_READ_REPLY,
				policy.evaluateClipboardRequest(read, 2000L).action);
		assertEquals(TerminalProtocolPolicy.ClipboardAction.EMPTY_READ_REPLY,
				policy.evaluateClipboardRequest(read, 2500L).action);
		assertEquals(TerminalProtocolPolicy.ClipboardAction.READ_ALLOWED,
				policy.evaluateClipboardRequest(read, 3000L).action);

		policy.setClipboardReadsEnabled(false);
		for (int i = 0; i < TerminalProtocolPolicy.CLIPBOARD_READ_BURST + 1; i++)
			assertEquals(TerminalProtocolPolicy.ClipboardAction.EMPTY_READ_REPLY,
					policy.evaluateClipboardRequest(read, 4000L).action);
	}

	public void testClipboardWriteConfirmationGatingAndCancellation() {
		TerminalProtocolPolicy policy = new TerminalProtocolPolicy();
		policy.setClipboardWritesEnabled(true);
		TerminalClipboardRequest write = clipboard("52;c;SGVsbG8=", GhosttyOscProtocol.Terminator.BEL);

		TerminalProtocolPolicy.ClipboardDecision first = policy.evaluateClipboardRequest(write);
		assertEquals(TerminalProtocolPolicy.ClipboardAction.WRITE_REQUIRES_CONFIRMATION, first.action);
		assertTrue(first.pendingRequestId > 0);
		assertEquals(1, policy.pendingClipboardRequestCount());
		assertEquals(5, policy.pendingClipboardBytes());

		TerminalClipboardRequest confirmed = policy.confirmPendingClipboardWrite(first.pendingRequestId);
		assertSame(write, confirmed);
		assertEquals(0, policy.pendingClipboardRequestCount());
		assertEquals(0, policy.pendingClipboardBytes());
		assertNull(policy.confirmPendingClipboardWrite(first.pendingRequestId));

		TerminalProtocolPolicy.ClipboardDecision second = policy.evaluateClipboardRequest(write);
		assertTrue(second.pendingRequestId != first.pendingRequestId);
		assertTrue(policy.cancelPendingClipboardWrite(second.pendingRequestId));
		assertFalse(policy.cancelPendingClipboardWrite(second.pendingRequestId));
		assertNull(policy.confirmPendingClipboardWrite(second.pendingRequestId));

		TerminalClipboardRequest clear = clipboard("52;c;", GhosttyOscProtocol.Terminator.BEL);
		TerminalProtocolPolicy.ClipboardDecision clearDecision = policy.evaluateClipboardRequest(clear);
		assertEquals(TerminalProtocolPolicy.ClipboardAction.WRITE_REQUIRES_CONFIRMATION, clearDecision.action);
		TerminalClipboardRequest confirmedClear = policy.confirmPendingClipboardWrite(clearDecision.pendingRequestId);
		assertSame(clear, confirmedClear);
		assertEquals(TerminalClipboardRequest.Kind.CLEAR, confirmedClear.kind);
	}

	public void testDisablingClipboardWritesCancelsPendingRequests() {
		TerminalProtocolPolicy policy = new TerminalProtocolPolicy();
		policy.setClipboardWritesEnabled(true);
		TerminalClipboardRequest write = clipboard("52;c;SGVsbG8=", GhosttyOscProtocol.Terminator.BEL);
		TerminalProtocolPolicy.ClipboardDecision decision = policy.evaluateClipboardRequest(write);
		assertEquals(TerminalProtocolPolicy.ClipboardAction.WRITE_REQUIRES_CONFIRMATION, decision.action);
		assertEquals(1, policy.pendingClipboardRequestCount());

		policy.setClipboardWritesEnabled(false);
		assertEquals(0, policy.pendingClipboardRequestCount());
		assertEquals(0, policy.pendingClipboardBytes());
		assertNull(policy.confirmPendingClipboardWrite(decision.pendingRequestId));
		assertEquals(TerminalProtocolPolicy.ClipboardAction.WRITE_DENIED_DISABLED,
				policy.evaluateClipboardRequest(write).action);
	}

	public void testClipboardPendingQueueAndByteBounds() {
		TerminalProtocolPolicy policy = new TerminalProtocolPolicy();
		policy.setClipboardWritesEnabled(true);
		TerminalClipboardRequest clear = clipboard("52;c;", GhosttyOscProtocol.Terminator.BEL);
		long[] ids = new long[TerminalProtocolPolicy.MAX_PENDING_CLIPBOARD_REQUESTS];
		for (int i = 0; i < ids.length; i++) {
			TerminalProtocolPolicy.ClipboardDecision decision = policy.evaluateClipboardRequest(clear);
			assertEquals(TerminalProtocolPolicy.ClipboardAction.WRITE_REQUIRES_CONFIRMATION, decision.action);
			ids[i] = decision.pendingRequestId;
		}
		TerminalProtocolPolicy.ClipboardDecision full = policy.evaluateClipboardRequest(clear);
		assertEquals(TerminalProtocolPolicy.ClipboardAction.WRITE_DENIED_QUEUE_FULL, full.action);
		assertEquals(-1L, full.pendingRequestId);
		assertEquals(TerminalProtocolPolicy.MAX_PENDING_CLIPBOARD_REQUESTS, policy.pendingClipboardRequestCount());

		policy.cancelAllPendingClipboardRequests();
		assertEquals(0, policy.pendingClipboardRequestCount());
		assertEquals(0, policy.pendingClipboardBytes());
		assertNull(policy.confirmPendingClipboardWrite(ids[0]));
		assertEquals(TerminalProtocolPolicy.ClipboardAction.WRITE_REQUIRES_CONFIRMATION,
				policy.evaluateClipboardRequest(clear).action);

		policy.cancelAllPendingClipboardRequests();
		String maxText = repeat('a', GhosttyOscProtocol.MAX_CLIPBOARD_DECODED_BYTES);
		TerminalClipboardRequest big =
				new TerminalClipboardRequest("c", TerminalClipboardRequest.Kind.WRITE, maxText,
						GhosttyOscProtocol.Terminator.BEL);
		TerminalClipboardRequest tiny =
				new TerminalClipboardRequest("c", TerminalClipboardRequest.Kind.WRITE, "x",
						GhosttyOscProtocol.Terminator.BEL);
		TerminalProtocolPolicy.ClipboardDecision first = policy.evaluateClipboardRequest(big);
		TerminalProtocolPolicy.ClipboardDecision second = policy.evaluateClipboardRequest(big);
		assertEquals(TerminalProtocolPolicy.ClipboardAction.WRITE_REQUIRES_CONFIRMATION, first.action);
		assertEquals(TerminalProtocolPolicy.ClipboardAction.WRITE_REQUIRES_CONFIRMATION, second.action);
		assertEquals(TerminalProtocolPolicy.MAX_PENDING_CLIPBOARD_BYTES, policy.pendingClipboardBytes());
		assertEquals(TerminalProtocolPolicy.ClipboardAction.WRITE_DENIED_QUEUE_FULL,
				policy.evaluateClipboardRequest(tiny).action);
		assertTrue(policy.cancelPendingClipboardWrite(first.pendingRequestId));
		assertEquals(TerminalProtocolPolicy.ClipboardAction.WRITE_REQUIRES_CONFIRMATION,
				policy.evaluateClipboardRequest(tiny).action);
		assertEquals(GhosttyOscProtocol.MAX_CLIPBOARD_DECODED_BYTES + 1, policy.pendingClipboardBytes());
	}

	public void testClipboardSelectionPolicyConfiguration() {
		TerminalProtocolPolicy policy = new TerminalProtocolPolicy();
		byte[] primary = "52;p;SGVsbG8=".getBytes(StandardCharsets.UTF_8);
		assertEquals(GhosttyOscProtocol.ParseStatus.IGNORED,
				policy.parseClipboardRequest(primary, 0, primary.length, GhosttyOscProtocol.Terminator.BEL).status);

		policy.setClipboardAllowedSelections("cp");
		GhosttyOscProtocol.Result<TerminalClipboardRequest> allowed =
				policy.parseClipboardRequest(primary, 0, primary.length, GhosttyOscProtocol.Terminator.BEL);
		assertEquals(GhosttyOscProtocol.ParseStatus.OK, allowed.status);
		assertEquals("p", allowed.value.selection);

		policy.setClipboardAllowedSelections("");
		assertEquals(GhosttyOscProtocol.ParseStatus.IGNORED,
				policy.parseClipboardRequest(primary, 0, primary.length, GhosttyOscProtocol.Terminator.BEL).status);

		try {
			policy.setClipboardAllowedSelections("c!");
			fail("expected invalid selection configuration to be rejected");
		} catch (IllegalArgumentException expected) {
			// expected
		}
		try {
			policy.setClipboardAllowedSelections(null);
			fail("expected null selection configuration to be rejected");
		} catch (IllegalArgumentException expected) {
			// expected
		}
	}

}
