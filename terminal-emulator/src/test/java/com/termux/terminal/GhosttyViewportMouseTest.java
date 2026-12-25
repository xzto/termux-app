package com.termux.terminal;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** JVM tests for GhosttyViewport mouse routing over a fake native bridge. */
public class GhosttyViewportMouseTest {

    private static final class FakeSource extends GhosttyViewportSource {
        final List<String> calls = new ArrayList<>();
        byte[] encoded = {0x1b, '['};
        RuntimeException failure;
        int encodedCalls;
        int[] mouseState = {TerminalViewport.POINTER_SHAPE_DEFAULT,
            GhosttyVt.MOUSE_SHIFT_CAPTURE_UNSET};
        RuntimeException mouseStateFailure;

        @Override public int[] state() {
            int[] state = new int[GhosttyVt.STATE_WORD_COUNT];
            state[GhosttyVt.STATE_COLUMNS] = 10;
            state[GhosttyVt.STATE_ROWS] = 4;
            state[GhosttyVt.STATE_HISTORY_ROWS] = 0;
            state[GhosttyVt.STATE_FOREGROUND] = -1;
            state[GhosttyVt.STATE_BACKGROUND] = -1;
            state[GhosttyVt.STATE_CURSOR_COLOR] = -1;
            return state;
        }

        @Override public int[] mouseState() {
            if (mouseStateFailure != null) throw mouseStateFailure;
            return mouseState == null ? null : mouseState.clone();
        }

        @Override public int[] colors() {
            int[] palette = new int[259];
            Arrays.fill(palette, -1);
            return palette;
        }

        @Override public int[] copyRow(int externalRow) { return null; }

        @Override public String hyperlink(int x, int y) { return null; }

        @Override public void setViewportRow(int row) { }

        @Override public void clearScrollCounter() { }

        @Override public byte[] encodeMouse(int action, int button, int mods, int column, int row) {
            encodedCalls++;
            calls.add(action + ":" + button + ":" + mods + ":" + column + ":" + row);
            if (failure != null) throw failure;
            return encoded;
        }
    }

    private static final class FakeOutput implements GhosttyViewport.MouseOutput {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int writes;

        @Override public void write(byte[] data, int offset, int count) {
            writes++;
            bytes.write(data, offset, count);
        }
    }

    @Test
    public void mapsTerminalMouseConstantsAndModifiersToNativeEvents() {
        FakeSource source = new FakeSource();
        FakeOutput output = new FakeOutput();
        byte[] encoded = {0x1b, '[', '<', 'x'};
        source.encoded = encoded;
        GhosttyViewport viewport = new GhosttyViewport(source, output);

        viewport.sendMouseEvent(TerminalConstants.MOUSE_LEFT_BUTTON, 3, 2, true);
        viewport.sendMouseEvent(TerminalConstants.MOUSE_LEFT_BUTTON, 3, 2, false,
            TerminalKeyEvent.MOD_SHIFT | TerminalKeyEvent.MOD_CTRL);
        viewport.sendMouseEvent(TerminalConstants.MOUSE_LEFT_BUTTON_MOVED, 4, 2, true);
        viewport.sendMouseEvent(TerminalConstants.MOUSE_WHEELUP_BUTTON, 5, 1, true);
        viewport.sendMouseEvent(TerminalConstants.MOUSE_WHEELDOWN_BUTTON, 6, 1, false);

        assertEquals(Arrays.asList(
            "0:1:0:3:2",
            "1:1:3:3:2",
            "2:1:0:4:2",
            "0:4:0:5:1",
            "1:5:0:6:1"
        ), source.calls);
        assertEquals(5, output.writes);
        byte[] expected = new byte[encoded.length * 5];
        for (int i = 0; i < 5; i++)
            System.arraycopy(encoded, 0, expected, i * encoded.length, encoded.length);
        assertArrayEquals(expected, output.bytes.toByteArray());
    }

    @Test
    public void mapsButtonsMotionAndButtonlessHoverToNativeEvents() {
        FakeSource source = new FakeSource();
        FakeOutput output = new FakeOutput();
        GhosttyViewport viewport = new GhosttyViewport(source, output);

        viewport.sendMouseEvent(TerminalConstants.MOUSE_RIGHT_BUTTON, 2, 2, true);
        viewport.sendMouseEvent(TerminalConstants.MOUSE_MIDDLE_BUTTON, 2, 2, false);
        viewport.sendMouseEvent(TerminalConstants.MOUSE_RIGHT_BUTTON_MOVED, 3, 2, true);
        viewport.sendMouseEvent(TerminalConstants.MOUSE_MIDDLE_BUTTON_MOVED, 3, 2, true);
        viewport.sendMouseEvent(TerminalConstants.MOUSE_NO_BUTTON_MOVED, 4, 2, true);

        assertEquals(Arrays.asList(
            "0:2:0:2:2",
            "1:3:0:2:2",
            "2:2:0:3:2",
            "2:3:0:3:2",
            "2:0:0:4:2"
        ), source.calls);
        assertEquals(5, output.writes);
    }

    @Test
    public void masksUnknownModifierBitsAndIgnoresUnknownButtons() {
        FakeSource source = new FakeSource();
        FakeOutput output = new FakeOutput();
        GhosttyViewport viewport = new GhosttyViewport(source, output);

        viewport.sendMouseEvent(TerminalConstants.MOUSE_LEFT_BUTTON, 1, 1, true,
            TerminalKeyEvent.MOD_ALT | (1 << 20));
        viewport.sendMouseEvent(99, 1, 1, true);

        assertEquals(Arrays.asList("0:1:4:1:1"), source.calls);
        assertEquals(1, output.writes);
    }

    @Test
    public void skipsEmptyRequestsAndMissingOutput() {
        FakeSource source = new FakeSource();
        FakeOutput output = new FakeOutput();
        GhosttyViewport viewport = new GhosttyViewport(source, output);

        source.encoded = new byte[0];
        viewport.sendMouseEvent(TerminalConstants.MOUSE_LEFT_BUTTON, 1, 1, true);
        source.encoded = null;
        viewport.sendMouseEvent(TerminalConstants.MOUSE_LEFT_BUTTON, 1, 1, true);
        assertEquals(2, source.encodedCalls);
        assertEquals(0, output.writes);

        GhosttyViewport silent = new GhosttyViewport(source, null);
        silent.sendMouseEvent(TerminalConstants.MOUSE_LEFT_BUTTON, 1, 1, true);
        assertEquals(2, source.encodedCalls);
    }

    @Test
    public void exposesBoundedPointerShapeAndShiftCapture() {
        FakeSource source = new FakeSource();
        GhosttyViewport viewport = new GhosttyViewport(source, null);
        assertEquals(TerminalViewport.POINTER_SHAPE_DEFAULT, viewport.getPointerShape());
        assertTrue(!viewport.isMouseShiftCaptureEnabled());

        source.mouseState = new int[]{TerminalViewport.POINTER_SHAPE_POINTER,
            GhosttyVt.MOUSE_SHIFT_CAPTURE_TRUE};
        viewport.invalidate();
        assertEquals(TerminalViewport.POINTER_SHAPE_POINTER, viewport.getPointerShape());
        assertTrue(viewport.isMouseShiftCaptureEnabled());

        source.mouseState = new int[]{TerminalViewport.POINTER_SHAPE_TEXT,
            GhosttyVt.MOUSE_SHIFT_CAPTURE_FALSE};
        viewport.invalidate();
        assertEquals(TerminalViewport.POINTER_SHAPE_TEXT, viewport.getPointerShape());
        assertTrue(!viewport.isMouseShiftCaptureEnabled());

        // Out-of-range native values and failed copies fall back to defaults.
        source.mouseState = new int[]{99, 99};
        viewport.invalidate();
        assertEquals(TerminalViewport.POINTER_SHAPE_DEFAULT, viewport.getPointerShape());
        assertTrue(!viewport.isMouseShiftCaptureEnabled());
        source.mouseStateFailure = new IllegalStateException("VT is closed");
        viewport.invalidate();
        assertEquals(TerminalViewport.POINTER_SHAPE_DEFAULT, viewport.getPointerShape());
        assertTrue(!viewport.isMouseShiftCaptureEnabled());
    }

    @Test
    public void freezeRetainsPointerShapeAndShiftCapture() {
        FakeSource source = new FakeSource();
        source.mouseState = new int[]{TerminalViewport.POINTER_SHAPE_CROSSHAIR,
            GhosttyVt.MOUSE_SHIFT_CAPTURE_TRUE};
        GhosttyViewport viewport = new GhosttyViewport(source, null);
        viewport.freeze();
        source.mouseStateFailure = new IllegalStateException("VT is closed");
        assertEquals(TerminalViewport.POINTER_SHAPE_CROSSHAIR, viewport.getPointerShape());
        assertTrue(viewport.isMouseShiftCaptureEnabled());

        // A later source change does not alter frozen state.
        source.mouseStateFailure = null;
        source.mouseState = new int[]{TerminalViewport.POINTER_SHAPE_WAIT,
            GhosttyVt.MOUSE_SHIFT_CAPTURE_FALSE};
        viewport.invalidate();
        assertEquals(TerminalViewport.POINTER_SHAPE_CROSSHAIR, viewport.getPointerShape());
        assertTrue(viewport.isMouseShiftCaptureEnabled());
    }

    @Test
    public void frozenOrClosedBackendProducesNoOutput() {
        FakeSource source = new FakeSource();
        FakeOutput output = new FakeOutput();
        GhosttyViewport viewport = new GhosttyViewport(source, output);

        viewport.freeze();
        viewport.sendMouseEvent(TerminalConstants.MOUSE_LEFT_BUTTON, 1, 1, true);
        assertEquals(0, source.encodedCalls);
        assertEquals(0, output.writes);

        FakeSource closed = new FakeSource();
        closed.failure = new IllegalStateException("VT is closed");
        GhosttyViewport closedViewport = new GhosttyViewport(closed, output);
        closedViewport.sendMouseEvent(TerminalConstants.MOUSE_LEFT_BUTTON, 1, 1, true);
        assertEquals(1, closed.encodedCalls);
        assertEquals(0, output.writes);
        assertTrue(output.bytes.size() == 0);
    }
}
