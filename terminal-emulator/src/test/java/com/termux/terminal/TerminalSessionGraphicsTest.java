package com.termux.terminal;

import com.termux.terminal.graphics.GraphicsFrame;
import com.termux.terminal.graphics.ImageSource;

import junit.framework.TestCase;

public class TerminalSessionGraphicsTest extends TestCase {

    private static final class FakeBackend implements SessionBackend {
        TerminalGraphics graphics;
        int graphicsCalls;
        int drains;
        int titles;
        int frames;
        int feeds;

        @Override public void feed(byte[] bytes, int length) { feeds++; }
        @Override public void resize(int columns, int rows, int cellWidth, int cellHeight) { }
        @Override public void reset() { }
        @Override public void updateTerminalSessionClient(TerminalSessionClient client) { }
        @Override public String getTitle() { titles++; return null; }
        @Override public TerminalViewport getViewport() { return null; }
        @Override public TerminalGraphics getGraphics() {
            graphicsCalls++;
            return graphics;
        }
        @Override public SessionFrame getFrame() { frames++; return null; }
        @Override public byte[] drainReplies() { drains++; return new byte[0]; }
        @Override public void complete(int exitStatus) { }
        @Override public void close() { }
    }

    private static final class FakeGraphics implements TerminalGraphics {
        @Override public GraphicsFrame getGraphicsFrame() { return null; }
        @Override public ImageSource getImageSource() { return null; }
        @Override public GraphicsFrame prepareGraphics(long nowMs) { return null; }
    }

    private static final class OpenSession {
        final FakeBackend backend = new FakeBackend();
        final TerminalSession session;

        OpenSession() {
            session = new TerminalSession("/system/bin/sh", "/",
                new String[]{"/system/bin/sh"}, new String[0], 10, null,
                (o, c, r, w, h, t, cl) -> backend);
            try {
                session.updateSize(80, 24, 8, 16);
                fail("Native spawn must fail in JVM unit tests");
            } catch (RuntimeException | Error expected) {
                // Expected before the fake backend can be used without a PTY.
            }
            session.mBackendClosed = false;
            backend.graphicsCalls = 0;
            backend.drains = 0;
            backend.titles = 0;
            backend.frames = 0;
            backend.feeds = 0;
        }
    }

    public void testGraphicsNullBeforeBackendInitialization() {
        TerminalSession session = new TerminalSession("/system/bin/sh", "/",
            new String[]{"/system/bin/sh"}, new String[0], 10, null);
        assertNull(session.getGraphics());
    }

    public void testGraphicsDelegatesWithoutSideEffects() {
        OpenSession open = new OpenSession();
        assertNull(open.session.getGraphics());
        assertEquals(1, open.backend.graphicsCalls);

        FakeGraphics graphics = new FakeGraphics();
        open.backend.graphics = graphics;
        assertSame(graphics, open.session.getGraphics());
        assertEquals(2, open.backend.graphicsCalls);
        assertEquals(0, open.backend.drains);
        assertEquals(0, open.backend.titles);
        assertEquals(0, open.backend.frames);
        assertEquals(0, open.backend.feeds);

        open.session.mBackendClosed = true;
        assertSame(graphics, open.session.getGraphics());
        assertEquals(3, open.backend.graphicsCalls);
    }

}
