package com.termux.terminal;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.lang.reflect.Method;

@RunWith(RobolectricTestRunner.class)
public class PasteRoutingTest {

    private static final class RecordingBackend implements SessionBackend {
        String pastedText;
        int pasteCalls;

        @Override public void feed(byte[] bytes, int length) { }
        @Override public void resize(int columns, int rows, int cellWidth, int cellHeight) { }
        @Override public void reset() { }
        @Override public void updateTerminalSessionClient(TerminalSessionClient client) { }
        @Override public String getTitle() { return null; }
        @Override public TerminalEmulator getEmulator() { return null; }
        @Override public TerminalViewport getViewport() { return null; }
        @Override public SessionFrame getFrame() { return null; }
        @Override public byte[] drainReplies() { return new byte[0]; }
        @Override public boolean pasteText(String text) {
            pasteCalls++;
            pastedText = text;
            return true;
        }
        @Override public void complete(int exitStatus) { }
        @Override public void close() { }
    }

    private static TerminalSession openSession(RecordingBackend backend) {
        TerminalSession session = new TerminalSession("/system/bin/sh", "/",
            new String[]{"/system/bin/sh"}, new String[0], 10,
            (TerminalSessionClient) java.lang.reflect.Proxy.newProxyInstance(
                TerminalSessionClient.class.getClassLoader(),
                new Class<?>[]{TerminalSessionClient.class},
                (proxy, method, args) -> {
                    if (method.getReturnType() == boolean.class) return false;
                    if (method.getReturnType() == int.class) return 0;
                    return null;
                }),
            (output, columns, rows, cellWidth, cellHeight, transcriptRows, client) -> backend);
        try {
            session.updateSize(80, 24, 8, 16);
            Assert.fail("Native spawn must fail in JVM unit tests");
        } catch (RuntimeException | Error expected) {
            // Expected before the fake backend can be used without a PTY.
        }
        session.mBackendClosed = false;
        session.mOutboundSink = (data, offset, count) -> ByteQueue.OfferResult.ACCEPTED;
        session.mShellPid = 1234;
        return session;
    }

    private static void appPaste(TerminalSession session, String text) throws Exception {
        Class<?> client = Class.forName("com.termux.app.terminal.TermuxTerminalSessionActivityClient");
        Method paste = client.getDeclaredMethod("pasteText", TerminalSession.class, String.class);
        paste.setAccessible(true);
        paste.invoke(null, session, text);
    }

    @Test
    public void appPasteRoutesRawTextOnceAndRejectsOversized() throws Exception {
        RecordingBackend backend = new RecordingBackend();
        TerminalSession session = openSession(backend);

        appPaste(session, "line\ncontrol\u001b");
        Assert.assertEquals(1, backend.pasteCalls);
        Assert.assertEquals("line\ncontrol\u001b", backend.pastedText);

        StringBuilder oversized = new StringBuilder(64 * 1024 + 1);
        for (int i = 0; i < 64 * 1024 + 1; i++) oversized.append('a');
        appPaste(session, oversized.toString());
        Assert.assertEquals(1, backend.pasteCalls);
    }

}
