package com.termux.terminal;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import junit.framework.TestCase;

public class TerminalSessionCurrentDirectoryTest extends TestCase {

    private static final class NullOutput extends TerminalOutput {
        @Override public void write(byte[] data, int offset, int count) { }
        @Override public void titleChanged(String oldTitle, String newTitle) { }
        @Override public void onCopyTextToClipboard(String text) { }
        @Override public void onPasteTextFromClipboard() { }
        @Override public void onBell() { }
        @Override public void onColorsChanged() { }
    }

    private static final class FakeBackend implements SessionBackend {
        String directory;
        boolean retainDirectoryOnLifecycle;
        int closes;

        @Override public void feed(byte[] bytes, int length) { }
        @Override public void resize(int columns, int rows, int cellWidth, int cellHeight) { }
        @Override public void reset() {
            if (!retainDirectoryOnLifecycle) directory = null;
        }
        @Override public void updateTerminalSessionClient(TerminalSessionClient client) { }
        @Override public String getTitle() { return null; }
        @Override public String getCurrentWorkingDirectory() { return directory; }
        @Override public TerminalEmulator getEmulator() { return null; }
        @Override public TerminalViewport getViewport() { return null; }
        @Override public SessionFrame getFrame() { return null; }
        @Override public byte[] drainReplies() { return new byte[0]; }
        @Override public void complete(int exitStatus) {
            if (!retainDirectoryOnLifecycle) directory = null;
        }
        @Override public void close() { directory = null; closes++; }
    }

    private static final class OpenSession {
        final List<String> directories = new ArrayList<>();
        final List<String> events = new ArrayList<>();
        final AtomicInteger finishes = new AtomicInteger();
        final FakeBackend backend;
        final TerminalSession session;

        OpenSession() {
            this(false);
        }

        OpenSession(boolean retainDirectoryOnLifecycle) {
            backend = new FakeBackend();
            backend.retainDirectoryOnLifecycle = retainDirectoryOnLifecycle;
            TerminalSessionClient client = (TerminalSessionClient) Proxy.newProxyInstance(
                TerminalSessionClient.class.getClassLoader(),
                new Class<?>[]{TerminalSessionClient.class},
                (proxy, method, args) -> {
                    if ("onCurrentWorkingDirectoryChanged".equals(method.getName())) {
                        String directory = ((TerminalSession) args[0]).getCurrentWorkingDirectory();
                        directories.add(directory);
                        events.add("directory:" + directory);
                    } else if ("onSessionFinished".equals(method.getName())) {
                        finishes.incrementAndGet();
                        events.add("finished");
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
            session.mShellPid = 0;
            backend.closes = 0;
        }

        void report(String directory) {
            backend.directory = directory;
            session.updateSize(80, 24, 8, 16);
        }
    }

    private static Integer currentProcessPid() {
        File self = new File("/proc/self");
        if (!self.exists()) return null;
        try {
            return Integer.valueOf(self.getCanonicalFile().getName());
        } catch (IOException | NumberFormatException failure) {
            return null;
        }
    }

    public void testSessionPublishesSanitizedDirectoryChangesOnce() {
        OpenSession open = new OpenSession();
        assertNull(open.session.getCurrentWorkingDirectory());
        assertTrue(open.directories.isEmpty());

        open.report("/tmp");
        assertEquals("/tmp", open.session.getCurrentWorkingDirectory());
        assertEquals(Arrays.asList("/tmp"), open.directories);

        open.session.updateSize(80, 24, 8, 16);
        assertEquals(Arrays.asList("/tmp"), open.directories);

        open.report(null);
        assertNull(open.session.getCurrentWorkingDirectory());
        assertEquals(Arrays.asList("/tmp", null), open.directories);
    }

    public void testResetAndCloseClearReportedDirectory() throws Exception {
        OpenSession open = new OpenSession();
        open.report("/tmp");
        open.session.reset();
        assertNull(open.session.getCurrentWorkingDirectory());
        assertEquals(Arrays.asList("/tmp", null), open.directories);

        open.report("/srv");
        Method exit = TerminalSession.class.getDeclaredMethod("handleExperimentalExit", int.class);
        exit.setAccessible(true);
        exit.invoke(open.session, 0);
        assertNull(open.session.getCurrentWorkingDirectory());
        assertEquals(Arrays.asList("/tmp", null, "/srv", null), open.directories);
        assertEquals(1, open.finishes.get());
        assertEquals(Arrays.asList(
            "directory:/tmp", "directory:null", "directory:/srv", "directory:null", "finished"),
            open.events);
    }

    public void testSessionForcesClearingWhenBackendRetainsDirectory() throws Exception {
        OpenSession open = new OpenSession(true);
        open.report("/tmp");
        assertEquals("/tmp", open.session.getCurrentWorkingDirectory());

        open.session.reset();
        assertNull(open.session.getCurrentWorkingDirectory());
        assertEquals("/tmp", open.backend.directory);
        assertEquals(Arrays.asList("/tmp", null), open.directories);

        open.report("/srv");
        assertEquals("/srv", open.session.getCurrentWorkingDirectory());
        open.directories.clear();
        open.events.clear();

        Method exit = TerminalSession.class.getDeclaredMethod("handleExperimentalExit", int.class);
        exit.setAccessible(true);
        exit.invoke(open.session, 0);
        assertNull(open.session.getCurrentWorkingDirectory());
        assertEquals(Arrays.asList((String) null), open.directories);
        assertEquals(Arrays.asList("directory:null", "finished"), open.events);
        assertEquals(1, open.finishes.get());
    }

    public void testExplicitClearNotifiesOnce() {
        OpenSession open = new OpenSession();
        open.report("/tmp");
        open.session.clearCurrentWorkingDirectory();
        open.session.clearCurrentWorkingDirectory();
        assertEquals(Arrays.asList("/tmp", null), open.directories);
    }

    public void testLegacyJavaFallsBackToCwdWhileNonLegacyStaysNull() {
        JavaSessionBackend backend = new JavaSessionBackend(new NullOutput(), 10, 4, 8, 16, 10, null);
        try {
            byte[] bytes = "\033]7;file:///tmp\007".getBytes(StandardCharsets.UTF_8);
            backend.feed(bytes, bytes.length);
            assertNull(backend.getCurrentWorkingDirectory());
        } finally {
            backend.close();
        }
        TerminalSession legacy = new TerminalSession("/system/bin/sh", "/",
            new String[]{"/system/bin/sh"}, new String[0], 10, null, SessionBackendFactory.JAVA);
        assertNull(legacy.getCurrentWorkingDirectory());
        legacy.clearCurrentWorkingDirectory();

        OpenSession open = new OpenSession();
        assertNull(open.session.getCurrentWorkingDirectory());
        Integer pid = currentProcessPid();
        if (pid != null) {
            legacy.mShellPid = pid;
            open.session.mShellPid = pid;
            String expected = legacy.getCwd();
            if (expected != null) {
                assertEquals(expected, legacy.getCurrentWorkingDirectory());
                assertNull(open.session.getCurrentWorkingDirectory());
                open.report("/tmp");
                open.session.clearCurrentWorkingDirectory();
                assertNull(open.session.getCurrentWorkingDirectory());
            }
        }
    }
}
