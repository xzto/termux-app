package com.termux.terminal;

import com.termux.terminal.graphics.GraphicsFrame;
import com.termux.terminal.graphics.ImageFormat;
import com.termux.terminal.graphics.ImagePixels;
import com.termux.terminal.graphics.ImagePlacement;
import com.termux.terminal.graphics.ImageSource;

import junit.framework.TestCase;

public class TerminalGraphicsTest extends TestCase {

    private static final class NullOutput extends TerminalOutput {
        @Override public void write(byte[] data, int offset, int count) { }
        @Override public void titleChanged(String oldTitle, String newTitle) { }
        @Override public void onCopyTextToClipboard(String text) { }
        @Override public void onPasteTextFromClipboard() { }
        @Override public void onBell() { }
        @Override public void onColorsChanged() { }
    }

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
        @Override public TerminalEmulator getEmulator() { return null; }
        @Override public TerminalViewport getViewport() { return null; }
        @Override public SessionFrame getFrame() { frames++; return null; }
        @Override public TerminalGraphics getGraphics() {
            graphicsCalls++;
            return graphics;
        }
        @Override public byte[] drainReplies() { drains++; return new byte[0]; }
        @Override public void complete(int exitStatus) { }
        @Override public void close() { }
    }

    private static final class FakeGraphics implements TerminalGraphics {
        final GraphicsFrame frame;
        final ImageSource source;
        long preparedNowMs = -1;

        FakeGraphics(GraphicsFrame frame, ImageSource source) {
            this.frame = frame;
            this.source = source;
        }

        @Override public GraphicsFrame getGraphicsFrame() { return frame; }
        @Override public ImageSource getImageSource() { return source; }
        @Override public GraphicsFrame prepareGraphics(long nowMs) {
            if (nowMs < 0) throw new IllegalArgumentException("nowMs < 0");
            preparedNowMs = nowMs;
            return frame;
        }
    }

    private static ImagePlacement placement(long imageId, long generation) {
        return new ImagePlacement(ImagePlacement.PROTOCOL_KITTY, imageId, generation,
            ImagePlacement.LAYER_ABOVE_TEXT, 3, 0, 0, 1, 1, 0, 0, 1, 1,
            0, 0, 1, 1, 7, ImagePlacement.KittyKind.FIXED);
    }

    private static TerminalSession openWithFake(FakeBackend backend) {
        TerminalSession session = new TerminalSession("/system/bin/sh", "/",
            new String[]{"/system/bin/sh"}, new String[0], 10, null,
            (o, c, r, w, h, t, cl) -> backend);
        boolean spawnFailed = false;
        try {
            session.updateSize(80, 24, 8, 16);
        } catch (RuntimeException | Error expected) {
            // Expected before the fake backend can be used without a PTY.
            spawnFailed = true;
        }
        assertTrue("Native spawn must fail in JVM unit tests", spawnFailed);
        session.mBackendClosed = false;
        backend.graphicsCalls = 0;
        backend.drains = 0;
        backend.titles = 0;
        backend.frames = 0;
        backend.feeds = 0;
        return session;
    }

    public void testDefaultAndJavaPathsDisableGraphics() {
        JavaSessionBackend backend = new JavaSessionBackend(new NullOutput(), 10, 4, 8, 16, 10, null);
        try {
            assertNull(backend.getGraphics());
        } finally {
            backend.close();
        }
        TerminalSession session = new TerminalSession("/system/bin/sh", "/",
            new String[]{"/system/bin/sh"}, new String[0], 10, null);
        assertNull(session.getGraphics());
    }

    public void testSessionDelegatesGraphicsWithoutTouchingOtherBackendCalls() {
        FakeBackend backend = new FakeBackend();
        TerminalSession session = openWithFake(backend);
        assertNull(session.getGraphics());
        assertEquals(1, backend.graphicsCalls);

        GraphicsFrame frame = new GraphicsFrame(4L, 5L, -1L,
            new ImagePlacement[]{placement(1L, 9L)});
        ImageSource source = (protocol, imageId, generation, maxBytes) -> {
            if (protocol != ImagePlacement.PROTOCOL_KITTY || imageId != 1L || generation != 9L)
                return null;
            return new ImagePixels(1, 1, ImageFormat.RGB, new byte[]{1, 2, 3});
        };
        FakeGraphics graphics = new FakeGraphics(frame, source);
        backend.graphics = graphics;

        assertSame(graphics, session.getGraphics());
        assertEquals(2, backend.graphicsCalls);
        assertEquals(0, backend.drains);
        assertEquals(0, backend.titles);
        assertEquals(0, backend.frames);
        assertEquals(0, backend.feeds);

        assertSame(frame, graphics.getGraphicsFrame());
        assertSame(source, graphics.getImageSource());
        assertSame(frame, graphics.prepareGraphics(42L));
        assertEquals(42L, graphics.preparedNowMs);
        assertNotNull(source.fetchImage(ImagePlacement.PROTOCOL_KITTY, 1L, 9L, 4));
        assertNull(source.fetchImage(ImagePlacement.PROTOCOL_KITTY, 1L, 10L, 4));

        session.mBackendClosed = true;
        assertSame(graphics, session.getGraphics());
        assertEquals(3, backend.graphicsCalls);
    }

}
