package com.termux.terminal;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import junit.framework.TestCase;

public class TerminalSessionIdentityTest extends TestCase {

    private static final class FakeBackend implements SessionBackend {
        final List<String> xtversions = new ArrayList<>();
        final List<int[]> cursorDefaults = new ArrayList<>();
        int drains;
        int closes;

        @Override public void feed(byte[] bytes, int length) { }
        @Override public void resize(int columns, int rows, int cellWidth, int cellHeight) { }
        @Override public void reset() { }
        @Override public void updateTerminalSessionClient(TerminalSessionClient client) { }
        @Override public void setXtversion(String identity) { xtversions.add(identity); }
        @Override public void setCursorDefaults(int style, boolean blink) {
            cursorDefaults.add(new int[]{style, blink ? 1 : 0});
        }
        @Override public String getTitle() { return null; }
        @Override public TerminalEmulator getEmulator() { return null; }
        @Override public TerminalViewport getViewport() { return null; }
        @Override public SessionFrame getFrame() { return null; }
        @Override public byte[] drainReplies() {
            drains++;
            return new byte[0];
        }
        @Override public void complete(int exitStatus) { }
        @Override public void close() { closes++; }
    }

    private static TerminalSessionClient client() {
        return (TerminalSessionClient) Proxy.newProxyInstance(
            TerminalSessionClient.class.getClassLoader(),
            new Class<?>[]{TerminalSessionClient.class},
            (proxy, method, args) -> {
                if (method.getReturnType() == boolean.class) return false;
                if (method.getReturnType() == int.class) return 0;
                return null;
            });
    }

    private static final class OpenSession {
        final TerminalSession session;
        final FakeBackend backend;

        OpenSession() {
            backend = new FakeBackend();
            session = new TerminalSession("/system/bin/sh", "/",
                new String[]{"/system/bin/sh"}, new String[0], 10, client(),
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
    }

    public void testIdentityAndCursorDefaultsRouteToNativeBackend() {
        OpenSession open = new OpenSession();
        open.session.setXtversion("Termux 0.118.0");
        open.session.setCursorDefaults(TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR, true);
        assertEquals(Arrays.asList("Termux 0.118.0"), open.backend.xtversions);
        assertEquals(1, open.backend.cursorDefaults.size());
        assertEquals(TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR, open.backend.cursorDefaults.get(0)[0]);
        assertEquals(1, open.backend.cursorDefaults.get(0)[1]);

        open.session.setXtversion(null);
        open.session.setCursorDefaults(TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK, false);
        assertEquals(Arrays.asList("Termux 0.118.0", null), open.backend.xtversions);
        assertEquals(2, open.backend.cursorDefaults.size());
        assertEquals(TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK, open.backend.cursorDefaults.get(1)[0]);
        assertEquals(0, open.backend.cursorDefaults.get(1)[1]);
    }

    public void testValuesSetBeforeInitializationAreAppliedToBackend() {
        FakeBackend backend = new FakeBackend();
        TerminalSession session = new TerminalSession("/system/bin/sh", "/",
            new String[]{"/system/bin/sh"}, new String[0], 10, client(),
            (output, columns, rows, cellWidth, cellHeight, transcriptRows, sessionClient) -> backend);
        session.setXtversion("Termux 1.0");
        session.setCursorDefaults(TerminalEmulator.TERMINAL_CURSOR_STYLE_UNDERLINE, true);
        try {
            session.updateSize(80, 24, 8, 16);
            fail("Native spawn must fail in JVM unit tests");
        } catch (RuntimeException | Error expected) {
            // Initial config is applied before the JVM-only spawn failure.
        }
        assertEquals(Arrays.asList("Termux 1.0"), backend.xtversions);
        assertEquals(1, backend.cursorDefaults.size());
        assertEquals(TerminalEmulator.TERMINAL_CURSOR_STYLE_UNDERLINE, backend.cursorDefaults.get(0)[0]);
        assertEquals(1, backend.cursorDefaults.get(0)[1]);
    }

    public void testInvalidXtversionIsRejectedAndPreservesPreviousValue() {
        String[] invalid = {
            "Termux\u0000", "Termux\t1.0", "Termux\n", "Termux\u001f",
            "Termux\u007f", "Termux\u00e9", "Termux\u2603"
        };
        OpenSession open = new OpenSession();
        open.session.setXtversion("Termux 0.118.0");
        assertEquals(Arrays.asList("Termux 0.118.0"), open.backend.xtversions);
        for (String value : invalid) {
            try {
                open.session.setXtversion(value);
                fail("Invalid XTVERSION identity must be rejected: " + value);
            } catch (IllegalArgumentException expected) {
                // Only printable ASCII is accepted.
            }
        }
        assertEquals(Arrays.asList("Termux 0.118.0"), open.backend.xtversions);

        FakeBackend startupBackend = new FakeBackend();
        TerminalSession startup = new TerminalSession("/system/bin/sh", "/",
            new String[]{"/system/bin/sh"}, new String[0], 10, client(),
            (output, columns, rows, cellWidth, cellHeight, transcriptRows, sessionClient) -> startupBackend);
        startup.setXtversion("Termux 1.0");
        try {
            startup.setXtversion("Termux\u0000bad");
            fail("Invalid XTVERSION identity must be rejected before initialization");
        } catch (IllegalArgumentException expected) {
            // Rejected before it can poison startup.
        }
        try {
            startup.updateSize(80, 24, 8, 16);
            fail("Native spawn must fail in JVM unit tests");
        } catch (RuntimeException | Error expected) {
            // Initial config is applied before the JVM-only spawn failure.
        }
        assertEquals(Arrays.asList("Termux 1.0"), startupBackend.xtversions);
    }

    public void testValidationAndThreadAffinity() {
        OpenSession open = new OpenSession();
        try {
            open.session.setXtversion(new String(new char[129]).replace('\0', 'a'));
            fail("Oversized XTVERSION identity must be rejected");
        } catch (IllegalArgumentException expected) {
            // Bounded response.
        }
        try {
            open.session.setCursorDefaults(99, true);
            fail("Unknown cursor style must be rejected");
        } catch (IllegalArgumentException expected) {
            // Only TerminalEmulator cursor style constants are accepted.
        }
        assertTrue(open.backend.xtversions.isEmpty());
        assertTrue(open.backend.cursorDefaults.isEmpty());

        Thread offMain = new Thread(() -> {
            open.session.setXtversion("Termux ignored");
            open.session.setCursorDefaults(TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR, true);
        });
        offMain.start();
        try {
            offMain.join(2000);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            fail("Interrupted waiting for threads");
        }
        assertTrue(open.backend.xtversions.isEmpty());
        assertTrue(open.backend.cursorDefaults.isEmpty());
    }

}
