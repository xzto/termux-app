package com.termux.terminal;

import android.os.Handler;
import android.os.Looper;

import androidx.test.platform.app.InstrumentationRegistry;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import junit.framework.TestCase;

/** Real PTY acceptance. Only the instrumentation thread waits for events or worker exit. */
public class GhosttyPtySessionTest extends TestCase {
    private static final long TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(15);
    private static final String SETUP =
        "stty -echo -icanon min 1 time 0 || exit 2; " +
        "expect() { IFS= read -r -t 30 line && [ \"$line\" = \"$1\" ]; }; " +
        // mksh read -t aborts a partial line when resize sends SIGWINCH; the resize wait blocks in read.
        "expect_resize() { IFS= read -r line && [ \"$line\" = \"$1\" ]; }; ";

    private static String script(boolean nativeBackend) {
        // A readiness title must follow its query: a PTY read can end anywhere. The
        // terminating user line makes extra, missing or reordered replies observable.
        String enableReports = nativeBackend ? "\\033[?2048h" : "";
        String reports = nativeBackend ? "${esc}[48;8;20;128;160t${esc}[48;12;40;216;360t" : "";
        return SETUP +
            "esc=$(printf '\\033') || exit 3; " +
            "printf '\\033[H\\033[6n\\033]0;QUERY\\007'; " +
            "expect \"${esc}[1;1RGO\" || exit 4; " +
            "printf '" + enableReports + "\\033]0;RESIZE\\007'; " +
            "expect_resize \"" + reports + "NEXT\" || exit 5; " +
            "[ \"$(stty size)\" = '12 40' ] || exit 6; " +
            "printf '\\033]0;SPLIT_UTF8\\007\\344\\270'; expect UTF8 || exit 7; " +
            "printf '\\255\\033]0;SPLIT_CSI\\007\\033[3;'; expect CSI || exit 8; " +
            "printf '4HFINAL\\033]0;DONE\\007'";
    }

    private static void main(Runnable action) throws Exception {
        // Don't throw a test assertion out of the app looper or wait indefinitely on it.
        FutureTask<Void> task = new FutureTask<>(action, null);
        assertTrue(new Handler(Looper.getMainLooper()).post(task));
        try {
            task.get(TIMEOUT_NANOS, TimeUnit.NANOSECONDS);
        } finally {
            task.cancel(false);
        }
    }

    private static final class Client implements TerminalSessionClient, AutoCloseable {
        private TerminalSession session;
        private int pid;
        private String title;
        private int finishes;
        private boolean offMain;
        private final List<String> directories = new ArrayList<>();
        private final List<String> events = new ArrayList<>();

        void start(String script, boolean nativeBackend) throws Exception {
            File cwd = InstrumentationRegistry.getInstrumentation().getTargetContext().getCacheDir();
            String[] args = {"/system/bin/sh", "-c", script};
            String[] env = {"PATH=/system/bin", "TERM=xterm-256color", "HOME=" + cwd.getAbsolutePath()};
            main(() -> {
                session = nativeBackend
                    ? new TerminalSession(args[0], cwd.getAbsolutePath(), args, env, 100, this, GhosttySessionBackend.FACTORY)
                    : new TerminalSession(args[0], cwd.getAbsolutePath(), args, env, 100, this);
                assertNull(session.getFrame());
                session.updateSize(20, 8, 8, 16);
                pid = session.getPid();
                assertTrue(pid > 0);
                assertEquals(nativeBackend, session.getEmulator() == null);
                assertEquals(nativeBackend, session.getFrame() != null);
            });
        }

        void send(String line) throws Exception {
            byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
            main(() -> session.write(bytes, 0, bytes.length));
        }

        @Override public synchronized void onTitleChanged(TerminalSession session) {
            if (Looper.myLooper() == Looper.getMainLooper()) title = session.getTitle();
            else offMain = true;
            notifyAll();
        }

        @Override public synchronized void onCurrentWorkingDirectoryChanged(TerminalSession session) {
            String directory = session.getCurrentWorkingDirectory();
            if (Looper.myLooper() == Looper.getMainLooper()) {
                directories.add(directory);
                events.add("directory:" + directory);
            } else {
                offMain = true;
            }
            notifyAll();
        }

        @Override public synchronized void onSessionFinished(TerminalSession session) {
            offMain |= Looper.myLooper() != Looper.getMainLooper();
            events.add("finished");
            finishes++;
            notifyAll();
        }

        void awaitTitle(String expected) throws Exception {
            synchronized (this) {
                long end = System.nanoTime() + TIMEOUT_NANOS;
                while (!offMain && finishes == 0 && !expected.equals(title)) {
                    long remaining = end - System.nanoTime();
                    if (remaining <= 0) break;
                    TimeUnit.NANOSECONDS.timedWait(this, remaining);
                }
                assertFalse("Callback off main thread", offMain);
                if (finishes == 0) {
                    assertEquals(expected, title);
                    return;
                }
            }
            main(() -> fail("Child exited before " + expected + ": " + session.getExitStatus()));
        }

        private static boolean sameDirectory(String actual, String expected) {
            return expected == null ? actual == null : expected.equals(actual);
        }

        void awaitDirectory(String expected) throws Exception {
            long end = System.nanoTime() + TIMEOUT_NANOS;
            synchronized (this) {
                while (!offMain && finishes == 0
                        && (directories.isEmpty()
                            || !sameDirectory(directories.get(directories.size() - 1), expected))) {
                    long remaining = end - System.nanoTime();
                    if (remaining <= 0) break;
                    TimeUnit.NANOSECONDS.timedWait(this, remaining);
                }
                assertFalse("Callback off main thread", offMain);
                if (finishes == 0) {
                    assertFalse("No directory callback", directories.isEmpty());
                    String last = directories.get(directories.size() - 1);
                    assertTrue("Expected directory " + expected + " but got " + directories,
                        sameDirectory(last, expected));
                    return;
                }
            }
            main(() -> fail("Child exited before directory " + expected));
        }

        private synchronized void awaitFinished() throws InterruptedException {
            long end = System.nanoTime() + TIMEOUT_NANOS;
            while (finishes == 0) {
                long remaining = end - System.nanoTime();
                if (remaining <= 0) fail("Timed out waiting for child exit; last title: " + title);
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
            }
            assertFalse("Callback off main thread", offMain);
        }

        void checkExit() throws Exception {
            awaitFinished();
            main(() -> {
                assertFalse(session.isRunning());
                assertEquals(0, session.getExitStatus());
            });
        }

        @Override public void close() throws Exception {
            main(() -> {
                if (session != null && session.getPid() > 0) {
                    pid = session.getPid();
                    session.finishIfRunning();
                }
            });
            if (pid <= 0) return;
            awaitFinished();
            long end = System.nanoTime() + TIMEOUT_NANOS;
            for (Thread thread : Thread.getAllStackTraces().keySet()) {
                String name = thread.getName();
                if (!name.startsWith("TermSession") || !name.endsWith("[pid=" + pid + "]")) continue;
                long remaining = end - System.nanoTime();
                if (remaining > 0) TimeUnit.NANOSECONDS.timedJoin(thread, remaining);
                assertFalse("Worker still running: " + name, thread.isAlive());
            }
            main(() -> assertEquals(1, finishes));
        }

        @Override public void onTextChanged(TerminalSession session) { }
        @Override public void onCopyTextToClipboard(TerminalSession session, String text) { }
        @Override public void onPasteTextFromClipboard(TerminalSession session) { }
        @Override public void onBell(TerminalSession session) { }
        @Override public void onColorsChanged(TerminalSession session) { }
        @Override public void onProgressChanged(TerminalSession session) { }
        @Override public void onTerminalCursorStateChange(boolean state) { }
        @Override public void setTerminalShellPid(TerminalSession session, int pid) { }
        @Override public Integer getTerminalCursorStyle() { return null; }
        @Override public void logError(String tag, String message) { }
        @Override public void logWarn(String tag, String message) { }
        @Override public void logInfo(String tag, String message) { }
        @Override public void logDebug(String tag, String message) { }
        @Override public void logVerbose(String tag, String message) { }
        @Override public void logStackTraceWithMessage(String tag, String message, Exception e) { }
        @Override public void logStackTrace(String tag, Exception e) { }
        @Override public boolean hasLogLevelDebug() { return false; }
        @Override public boolean hasLogLevelVerbose() { return false; }
    }

    private static String text(SessionFrame frame) {
        StringBuilder result = new StringBuilder();
        for (int y = 0; y < frame.getRows(); y++) {
            for (int x = 0; x < frame.getColumns(); x++) result.append(frame.getText(x, y));
            result.append('\n');
        }
        return result.toString();
    }

    private static void exchange(Client client) throws Exception {
        client.awaitTitle("QUERY");
        client.send("GO");
        client.awaitTitle("RESIZE");
        main(() -> client.session.updateSize(40, 12, 9, 18));
        client.send("NEXT");
        client.awaitTitle("SPLIT_UTF8");
        client.send("UTF8");
        client.awaitTitle("SPLIT_CSI");
        client.send("CSI");
        client.checkExit();
    }

    private static void checkOutput(String display) {
        assertTrue(display, display.contains("中"));
        assertTrue(display, display.contains("FINAL"));
        assertFalse(display, display.contains("NEXT"));
        assertTrue(display, display.contains("[Process completed - press Enter]"));
        assertEquals(display.indexOf("[Process completed"), display.lastIndexOf("[Process completed"));
    }

    public void testNativePtyAndIsolation() throws Exception {
        try (Client a = new Client(); Client b = new Client()) {
            a.start(script(true), true);
            b.start(SETUP + "printf '\\033]0;OTHER\\007'; expect EXIT || exit 9; printf 'ISOLATED'", true);
            b.awaitTitle("OTHER");
            exchange(a);
            b.send("EXIT");
            b.checkExit();
            main(() -> {
                assertNull(a.session.getEmulator());
                SessionFrame frame = a.session.getFrame();
                assertNotNull(frame);
                assertEquals(40, frame.getColumns());
                assertEquals(12, frame.getRows());
                assertEquals("中", frame.getText(0, 0));
                assertEquals("F", frame.getText(3, 2));
                checkOutput(text(frame));
                assertEquals("DONE", a.session.getTitle());
                assertEquals("OTHER", b.session.getTitle());
                String other = text(b.session.getFrame());
                assertTrue(other, other.contains("ISOLATED"));
                assertFalse(other.contains("FINAL"));
                a.session.updateSize(20, 8, 8, 16);
                assertSame(frame, a.session.getFrame());
                assertFalse(a.session.isRunning());
            });
        }
    }

    public void testDefaultJavaSelection() throws Exception {
        try (Client client = new Client()) {
            client.start(script(false), false);
            exchange(client);
            main(() -> {
                TerminalEmulator emulator = client.session.getEmulator();
                assertNotNull(emulator);
                assertNull(client.session.getFrame());
                assertEquals(40, emulator.getColumns());
                assertEquals(12, emulator.getRows());
                assertEquals("FINAL", emulator.getSelectedText(3, 2, 7, 2));
                assertEquals("DONE", client.session.getTitle());
                checkOutput(emulator.getScreen().getTranscriptText());
            });
        }
    }

    public void testNativeCurrentDirectoryCallbacksResetRisAndClose() throws Exception {
        String script = SETUP +
            "printf '\\033]7;file:///home/user/project\\007'; " +
            "expect SEND || exit 4; " +
            "printf '\\033]1337;CurrentDir=/home/user/my project\\007'; " +
            "expect AFTER_RESET || exit 5; " +
            "printf '\\033]7;file:///srv\\007'; " +
            "expect AFTER_RIS || exit 6; " +
            "printf '\\033c'; " +
            "expect DONE || exit 7; " +
            "printf '\\033]7;file:///tmp/exit\\007'; " +
            "expect EXIT || exit 8; " +
            "exit 0";
        try (Client client = new Client()) {
            client.start(script, true);
            client.awaitDirectory("/home/user/project");
            client.send("SEND");
            client.awaitDirectory("/home/user/my project");
            main(() -> {
                client.session.reset();
                assertNull(client.session.getCurrentWorkingDirectory());
            });
            client.awaitDirectory(null);
            client.send("AFTER_RESET");
            client.awaitDirectory("/srv");
            client.send("AFTER_RIS");
            client.awaitDirectory(null);
            client.send("DONE");
            client.awaitDirectory("/tmp/exit");
            client.send("EXIT");
            client.checkExit();
            synchronized (client) {
                assertEquals("/tmp/exit", client.directories.get(client.directories.size() - 2));
                assertNull(client.directories.get(client.directories.size() - 1));
                int clear = client.events.lastIndexOf("directory:null");
                int finished = client.events.lastIndexOf("finished");
                assertTrue("clear callback must precede onSessionFinished: " + client.events,
                    clear >= 0 && finished > clear);
            }
        }
    }

    private static void feed(SessionBackend backend, String input) {
        byte[] bytes = input.getBytes(StandardCharsets.UTF_8);
        backend.feed(bytes, bytes.length);
    }

    private static void replies(SessionBackend backend, String expected) {
        assertEquals(expected, new String(backend.drainReplies(), StandardCharsets.UTF_8));
        assertEquals(0, backend.drainReplies().length);
    }

    public void testNativeBackendResetAndRetainedFrame() throws Exception {
        main(() -> {
            try (SessionBackend backend = GhosttySessionBackend.FACTORY.create(null, 20, 8, 8, 16, 100, new Client())) {
                replies(backend, "");
                feed(backend, "\033]0;TITLE\007X\033[6n\033]9;4;1;42\007");
                assertEquals("TITLE", backend.getTitle());
                assertEquals(TerminalProgress.of(TerminalProgress.State.NORMAL, 42), backend.getProgress());
                replies(backend, "\033[1;2R");
                SessionFrame old = backend.getFrame();
                backend.feed(new byte[] {(byte) 0xe4, (byte) 0xb8}, 2);
                replies(backend, "");
                backend.reset();
                replies(backend, "");
                assertNull(backend.getTitle());
                assertSame(TerminalProgress.NONE, backend.getProgress());
                assertEquals("X", old.getText(0, 0));
                assertFalse(text(backend.getFrame()).contains("X"));
                feed(backend, "C\033]0;FINAL_TITLE\007FINAL\033]9;4;2;7\007");
                replies(backend, "");
                assertEquals("C", backend.getFrame().getText(0, 0));
                assertEquals(TerminalProgress.of(TerminalProgress.State.ERROR, 7), backend.getProgress());
                try {
                    backend.feed(new byte[65537], 65537);
                    fail("Oversized feed must fail before consumption");
                } catch (IllegalArgumentException expected) { }
                replies(backend, "");
                backend.complete(0);
                replies(backend, "");
                assertSame(TerminalProgress.NONE, backend.getProgress());
                SessionFrame retained = backend.getFrame();
                backend.complete(1);
                replies(backend, "");
                backend.close();
                backend.close();
                backend.reset();
                backend.resize(40, 12, 9, 18);
                assertSame(retained, backend.getFrame());
                assertEquals("FINAL_TITLE", backend.getTitle());
                assertTrue(text(retained).contains("FINAL"));
                assertTrue(text(retained).contains("Process completed"));
            }
        });
    }

    public void testSnapshotFailureRetainsFrameAndPendingReply() throws Exception {
        main(() -> {
            SessionBackend backend = GhosttySessionBackend.FACTORY.create(null, 20, 8, 8, 16, 100, new Client());
            SessionFrame saved;
            try {
                replies(backend, "");
                saved = backend.getFrame();
                // 150 seven-codepoint clusters exceed the bridge's 4 * 160 + 256 limit.
                StringBuilder input = new StringBuilder("\033[6n\033]0;LARGE\007");
                for (int i = 0; i < 150; i++) input.append("x\u0301\u0302\u0303\u0304\u0305\u0306");
                try {
                    feed(backend, input.toString());
                    fail("Expected oversized snapshot");
                } catch (IllegalStateException expected) { }
                replies(backend, "\033[1;1R");
            } finally {
                backend.close();
            }
            assertSame(saved, backend.getFrame());
            assertEquals("LARGE", backend.getTitle());
        });
    }

    public void testNativeBackendOverflowAndEarlyClose() throws Exception {
        main(() -> {
            SessionBackend backend = GhosttySessionBackend.FACTORY.create(null, 20, 8, 8, 16, 100, new Client());
            try {
                replies(backend, "");
                StringBuilder input = new StringBuilder("\033]0;CONSUMED\007X");
                for (int i = 0; i < 683; i++) input.append("\033[6n");
                try {
                    feed(backend, input.toString());
                    fail("Expected reply overflow after consumption");
                } catch (IllegalStateException expected) { }
                replies(backend, "");
            } finally {
                backend.close();
            }
            assertEquals("CONSUMED", backend.getTitle());
            assertEquals("X", backend.getFrame().getText(0, 0));
            assertEquals(1, backend.getFrame().getCursorColumn());
            replies(backend, "");
        });
    }
}
