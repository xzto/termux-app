package com.termux.terminal;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import junit.framework.TestCase;

public class TerminalSessionNotificationTest extends TestCase {

    private static final class NullOutput extends TerminalOutput {
        @Override public void write(byte[] data, int offset, int count) { }
        @Override public void titleChanged(String oldTitle, String newTitle) { }
        @Override public void onCopyTextToClipboard(String text) { }
        @Override public void onPasteTextFromClipboard() { }
        @Override public void onBell() { }
        @Override public void onColorsChanged() { }
    }

    private static final class FakeBackend implements SessionBackend {
        final List<TerminalNotification> pending = new ArrayList<>();
        boolean resetEvent;
        int closes;

        void enqueue(TerminalNotification notification) {
            pending.add(notification);
        }

        @Override public void feed(byte[] bytes, int length) { }
        @Override public void resize(int columns, int rows, int cellWidth, int cellHeight) { }
        @Override public void reset() { resetEvent = true; }
        @Override public void updateTerminalSessionClient(TerminalSessionClient client) { }
        @Override public String getTitle() { return null; }
        @Override public TerminalEmulator getEmulator() { return null; }
        @Override public TerminalViewport getViewport() { return null; }
        @Override public SessionFrame getFrame() { return null; }
        @Override public byte[] drainReplies() { return new byte[0]; }
        @Override public List<TerminalNotification> takeNotifications() {
            if (pending.isEmpty()) return java.util.Collections.emptyList();
            List<TerminalNotification> copy = new ArrayList<>(pending);
            pending.clear();
            return copy;
        }
        @Override public boolean takeNotificationsReset() {
            boolean value = resetEvent;
            resetEvent = false;
            return value;
        }
        @Override public void complete(int exitStatus) { }
        @Override public void close() { closes++; }
    }

    private static final class OpenSession {
        final List<TerminalNotification> notifications = new ArrayList<>();
        final List<TerminalSessionClient.NotificationBlockReason> blockedReasons = new ArrayList<>();
        final List<String> order = new ArrayList<>();
        final AtomicInteger clears = new AtomicInteger();
        final AtomicInteger finishes = new AtomicInteger();
        boolean focused;
        boolean visible;
        boolean canPost = true;
        final FakeBackend backend;
        final TerminalSession session;

        OpenSession() {
            backend = new FakeBackend();
            TerminalSessionClient client = (TerminalSessionClient) Proxy.newProxyInstance(
                TerminalSessionClient.class.getClassLoader(),
                new Class<?>[]{TerminalSessionClient.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "onNotification":
                            notifications.add((TerminalNotification) args[1]);
                            order.add("notification");
                            break;
                        case "onNotificationsCleared":
                            clears.incrementAndGet();
                            order.add("cleared");
                            break;
                        case "onNotificationBlocked":
                            blockedReasons.add((TerminalSessionClient.NotificationBlockReason) args[1]);
                            order.add("blocked");
                            break;
                        case "canPostNotifications":
                            return canPost;
                        case "isSessionFocused":
                            return focused;
                        case "isSessionVisible":
                            return visible;
                        case "onSessionFinished":
                            finishes.incrementAndGet();
                            order.add("finish");
                            break;
                        default:
                            break;
                    }
                    if (method.getReturnType() == boolean.class) return false;
                    if (method.getReturnType() == int.class) return 0;
                    return null;
                });
            session = new TerminalSession("/system/bin/sh", "/",
                new String[]{"/system/bin/sh"}, new String[0], 10, client,
                (output, columns, rows, cellWidth, cellHeight, transcriptRows, sessionClient) -> backend);
            try {
                session.updateSize(80, 24, 8, 16);
                fail("Native spawn must fail in JVM unit tests");
            } catch (RuntimeException | Error expected) {
                // Expected before the fake backend can be used without a PTY.
            }
            session.mBackendClosed = false;
            session.mOutboundSink = (data, offset, count) -> ByteQueue.OfferResult.ACCEPTED;
            session.mShellPid = 1234;
            backend.closes = 0;
        }

        void sync() {
            session.updateSize(80, 24, 8, 16);
        }
    }

    private static TerminalNotification notification(String title, String body) {
        return new TerminalNotification("", "", title, body, TerminalNotification.Urgency.NORMAL);
    }

    public void testNotificationsAreDisabledByDefault() {
        OpenSession open = new OpenSession();
        open.backend.enqueue(notification("Title", "Body"));
        open.sync();
        assertTrue(open.notifications.isEmpty());
        assertTrue(open.backend.pending.isEmpty());
        assertEquals(1, open.blockedReasons.size());
        assertEquals(TerminalSessionClient.NotificationBlockReason.DISABLED,
            open.blockedReasons.get(0));
    }

    public void testBlockedPermissionDoesNotConsumeTokensOrDedupe() {
        OpenSession open = new OpenSession();
        open.session.setNotificationsEnabled(true);
        open.canPost = false;
        open.backend.enqueue(new TerminalNotification("a", "o1", "T1", "B",
            TerminalNotification.Urgency.NORMAL));
        open.backend.enqueue(new TerminalNotification("b", "o2", "T2", "B",
            TerminalNotification.Urgency.NORMAL));
        open.backend.enqueue(new TerminalNotification("c", "o3", "T3", "B",
            TerminalNotification.Urgency.NORMAL));
        open.sync();
        assertTrue(open.notifications.isEmpty());
        assertEquals(3, open.blockedReasons.size());
        assertEquals(TerminalSessionClient.NotificationBlockReason.PERMISSION_DENIED,
            open.blockedReasons.get(0));

        open.canPost = true;
        open.backend.enqueue(new TerminalNotification("a", "o1", "T1", "B",
            TerminalNotification.Urgency.NORMAL));
        open.backend.enqueue(new TerminalNotification("b", "o2", "T2", "B",
            TerminalNotification.Urgency.NORMAL));
        open.backend.enqueue(new TerminalNotification("c", "o3", "T3", "B",
            TerminalNotification.Urgency.NORMAL));
        open.sync();
        assertEquals(2, open.notifications.size());
        assertEquals("T1", open.notifications.get(0).title);
        assertEquals("T2", open.notifications.get(1).title);
    }

    public void testDisablingClearsPostedNotificationAndCloseStillWorks() {
        OpenSession open = new OpenSession();
        open.session.setNotificationsEnabled(true);
        open.backend.enqueue(notification("Posted", "Body"));
        open.sync();
        assertEquals(1, open.notifications.size());
        assertEquals(0, open.clears.get());

        open.session.setNotificationsEnabled(false);
        assertEquals(1, open.clears.get());
        open.backend.enqueue(notification("Blocked", "Body"));
        open.sync();
        assertEquals(1, open.notifications.size());
        assertEquals(TerminalSessionClient.NotificationBlockReason.DISABLED,
            open.blockedReasons.get(0));

        open.canPost = false;
        open.backend.enqueue(new TerminalNotification("build", "", "", "",
            TerminalNotification.Urgency.NORMAL, true));
        open.sync();
        assertEquals(2, open.notifications.size());
        assertTrue(open.notifications.get(1).close);
    }

    public void testEnabledDeliverySuppressionAndRateLimit() {
        OpenSession open = new OpenSession();
        open.session.setNotificationsEnabled(true);
        open.backend.enqueue(notification("One", "Body"));
        open.backend.enqueue(notification("Two", "Body"));
        open.backend.enqueue(notification("Three", "Body"));
        open.sync();
        assertEquals(2, open.notifications.size());
        assertEquals("One", open.notifications.get(0).title);
        assertEquals("Two", open.notifications.get(1).title);

        // The backend queue is drained once; a later sync cannot duplicate it.
        open.sync();
        assertEquals(2, open.notifications.size());

        OpenSession focused = new OpenSession();
        focused.session.setNotificationsEnabled(true);
        focused.visible = true;
        focused.focused = true;
        focused.backend.enqueue(notification("Focused", "Body"));
        focused.sync();
        assertEquals(1, focused.notifications.size());
        assertEquals("Focused", focused.notifications.get(0).title);

        focused.backend.enqueue(new TerminalNotification("", "", "Suppressed", "Body",
            TerminalNotification.Urgency.NORMAL, TerminalNotification.Occasion.UNFOCUSED));
        focused.sync();
        assertEquals(1, focused.notifications.size());

        focused.focused = false;
        focused.backend.enqueue(new TerminalNotification("", "", "Unfocused", "Body",
            TerminalNotification.Urgency.NORMAL, TerminalNotification.Occasion.UNFOCUSED));
        focused.sync();
        assertEquals(2, focused.notifications.size());
        assertEquals("Unfocused", focused.notifications.get(1).title);

        OpenSession invisible = new OpenSession();
        invisible.session.setNotificationsEnabled(true);
        invisible.focused = false;
        invisible.visible = true;
        invisible.backend.enqueue(new TerminalNotification("", "", "Visible", "Body",
            TerminalNotification.Urgency.NORMAL, TerminalNotification.Occasion.INVISIBLE));
        invisible.sync();
        assertTrue(invisible.notifications.isEmpty());

        invisible.focused = true;
        invisible.visible = false;
        invisible.backend.enqueue(new TerminalNotification("", "", "Focused", "Body",
            TerminalNotification.Urgency.NORMAL, TerminalNotification.Occasion.INVISIBLE));
        invisible.sync();
        assertTrue(invisible.notifications.isEmpty());

        invisible.focused = false;
        invisible.backend.enqueue(new TerminalNotification("", "", "Hidden", "Body",
            TerminalNotification.Urgency.NORMAL, TerminalNotification.Occasion.INVISIBLE));
        invisible.sync();
        assertEquals(1, invisible.notifications.size());
        assertEquals("Hidden", invisible.notifications.get(0).title);
    }

    public void testResetCloseAndResetEventClearPostedNotifications() throws Exception {
        OpenSession open = new OpenSession();
        open.session.setNotificationsEnabled(true);
        open.backend.enqueue(notification("First", "Body"));
        open.sync();
        assertEquals(1, open.notifications.size());
        assertEquals(0, open.clears.get());

        open.backend.resetEvent = true;
        open.sync();
        assertEquals(1, open.clears.get());

        open.backend.enqueue(notification("Second", "Body"));
        open.sync();
        assertEquals(2, open.notifications.size());
        open.session.reset();
        assertEquals(2, open.clears.get());

        OpenSession exit = new OpenSession();
        exit.session.setNotificationsEnabled(true);
        exit.backend.enqueue(notification("Third", "Body"));
        exit.sync();
        assertEquals(1, exit.notifications.size());
        Method handleExit = TerminalSession.class.getDeclaredMethod("handleExperimentalExit", int.class);
        handleExit.setAccessible(true);
        handleExit.invoke(exit.session, 0);
        assertEquals(1, exit.clears.get());
        assertEquals(1, exit.backend.closes);
        assertEquals(1, exit.finishes.get());
        assertEquals("cleared", exit.order.get(exit.order.size() - 2));
        assertEquals("finish", exit.order.get(exit.order.size() - 1));
    }

    public void testCloseNotificationDoesNotMarkPostedOrConsumeRateToken() {
        OpenSession open = new OpenSession();
        open.session.setNotificationsEnabled(true);
        TerminalNotification close = new TerminalNotification("build", "", "", "",
            TerminalNotification.Urgency.NORMAL, true);
        open.backend.enqueue(close);
        open.backend.enqueue(notification("One", "Body"));
        open.backend.enqueue(notification("Two", "Body"));
        open.sync();
        assertEquals(3, open.notifications.size());
        assertTrue(open.notifications.get(0).close);
        assertEquals(2, open.notifications.size() - 1);
        open.session.clearNotifications();
        assertEquals(1, open.clears.get());

        OpenSession onlyClose = new OpenSession();
        onlyClose.session.setNotificationsEnabled(true);
        onlyClose.backend.enqueue(close);
        onlyClose.sync();
        assertEquals(1, onlyClose.notifications.size());
        onlyClose.session.clearNotifications();
        assertEquals(0, onlyClose.clears.get());
    }

    public void testJavaBackendNotificationNoOp() {
        JavaSessionBackend backend = new JavaSessionBackend(new NullOutput(), 10, 4, 8, 16, 10, null);
        try {
            byte[] bytes = "\033]9;hello\007\033]777;notify;T;B\007\033]99;i=n:d=1;p=body;x\007"
                .getBytes(StandardCharsets.UTF_8);
            backend.feed(bytes, bytes.length);
            assertTrue(backend.takeNotifications().isEmpty());
            assertFalse(backend.takeNotificationsReset());
            backend.reset();
            assertTrue(backend.takeNotifications().isEmpty());
            assertFalse(backend.takeNotificationsReset());
            backend.complete(0);
        } finally {
            backend.close();
        }
        assertTrue(backend.takeNotifications().isEmpty());
    }

}
