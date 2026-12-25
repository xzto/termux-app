package com.termux.terminal;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertThrows;

public class JavaSessionBackendTest extends TerminalTestCase {
    private SessionBackend createBackend() {
        return SessionBackendFactory.JAVA.create(mOutput, 80, 4, 13, 15, 8, null);
    }

    public void testDirectRepliesOnceAndPixelOnlyResize() {
        SessionBackend backend = createBackend();
        assertNotNull(backend.getEmulator());
        assertNull(backend.getFrame());
        assertEquals(0, backend.drainReplies().length);
        byte[] queries = "\033[6n\033[16t\033[6n".getBytes(StandardCharsets.UTF_8);
        backend.feed(queries, queries.length - 4);
        assertEquals("\033[1;1R\033[6;15;13t", mOutput.getOutputAndClear());
        assertEquals(0, backend.drainReplies().length);

        backend.resize(80, 4, 14, 17);
        assertEquals(0, backend.drainReplies().length);
        byte[] size = "\033[16t\033[14t".getBytes(StandardCharsets.UTF_8);
        backend.feed(size, size.length);
        assertEquals("\033[6;17;14t\033[4;68;1120t", mOutput.getOutputAndClear());
        assertEquals(0, backend.drainReplies().length);
        backend.close();
    }

    public void testRetainedTitleAndSingleCompletionAfterFinalOutput() {
        SessionBackend backend = createBackend();
        TerminalEmulator emulator = backend.getEmulator();
        assertNull(backend.getTitle());
        byte[] bytes = "\033]2;job\007\033]2;job\007final".getBytes(StandardCharsets.UTF_8);
        backend.feed(bytes, bytes.length);
        assertEquals("job", backend.getTitle());
        assertEquals(1, mOutput.titleChanges.size());
        assertEquals(new ChangedTitle(null, "job"), mOutput.titleChanges.get(0));
        backend.complete(7);
        assertThrows(IllegalStateException.class, () -> backend.feed(bytes, bytes.length));
        backend.complete(9);
        assertEquals(0, backend.drainReplies().length);
        backend.close();
        backend.close();
        backend.complete(0);
        assertSame(emulator, backend.getEmulator());
        assertEquals("job", backend.getTitle());
        assertEquals("final\n[Process completed (code 7) - press Enter]", emulator.getScreen().getTranscriptText());
        assertEquals(1, mOutput.titleChanges.size());
        assertEquals(0, backend.drainReplies().length);
        assertThrows(IllegalStateException.class, () -> backend.feed(bytes, bytes.length));
    }

    public void testDisplayOperationsSurviveCompletionAndClose() {
        SessionBackend backend = createBackend();
        TerminalEmulator emulator = backend.getEmulator();
        backend.complete(-15);
        backend.resize(81, 5, 14, 17);
        assertEquals(81, emulator.getColumns());
        assertEquals(5, emulator.getRows());
        backend.close();
        backend.resize(82, 6, 16, 19);
        assertEquals(82, emulator.getColumns());
        assertEquals(6, emulator.getRows());
        assertEquals(16, emulator.getCellWidthPixels());
        assertEquals(19, emulator.getCellHeightPixels());

        TerminalSessionClient client = (TerminalSessionClient) Proxy.newProxyInstance(
            TerminalSessionClient.class.getClassLoader(), new Class<?>[]{TerminalSessionClient.class},
            (proxy, method, args) -> {
                assertEquals("getTerminalCursorStyle", method.getName());
                return TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR;
            });
        backend.updateTerminalSessionClient(client);
        assertEquals(TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR, emulator.getCursorStyle());
        int changes = mOutput.colorsChanged;
        backend.reset();
        assertEquals(changes + 1, mOutput.colorsChanged);
        backend.updateTerminalSessionClient(null);
        assertEquals(TerminalEmulator.DEFAULT_TERMINAL_CURSOR_STYLE, emulator.getCursorStyle());
        assertSame(emulator, backend.getEmulator());
        assertEquals("[Process completed (signal 15) - press Enter]", emulator.getScreen().getTranscriptText());
    }

    public void testEarlyCloseAndFeedBounds() {
        SessionBackend backend = createBackend();
        byte[] bytes = {'X'};
        assertThrows(IndexOutOfBoundsException.class, () -> backend.feed(bytes, -1));
        assertThrows(IndexOutOfBoundsException.class, () -> backend.feed(bytes, 2));
        backend.feed(bytes, 0);
        backend.close();
        backend.close();
        backend.complete(0);
        assertThrows(IllegalStateException.class, () -> backend.feed(bytes, 1));
        assertEquals("", backend.getEmulator().getScreen().getTranscriptText());
    }

    public void testIdentityAndCursorDefaultsAreNoOpsForJava() {
        SessionBackend backend = createBackend();
        backend.setXtversion("Termux 0.118.0");
        backend.setCursorDefaults(TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR, true);
        assertEquals(0, backend.drainReplies().length);
        backend.close();
    }

    public void testSuccessfulCompletion() {
        SessionBackend backend = createBackend();
        backend.complete(0);
        backend.close();
        assertEquals("[Process completed - press Enter]", backend.getEmulator().getScreen().getTranscriptText());
    }
}
