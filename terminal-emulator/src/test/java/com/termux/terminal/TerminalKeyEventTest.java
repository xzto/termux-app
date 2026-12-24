package com.termux.terminal;

import java.nio.charset.StandardCharsets;

import junit.framework.TestCase;

public class TerminalKeyEventTest extends TestCase {

    public void testUtf8BytesAreCopiedAndValidated() {
        byte[] source = "😀".getBytes(StandardCharsets.UTF_8);
        TerminalKeyEvent event = new TerminalKeyEvent(TerminalKeyEvent.Key.A, TerminalKeyEvent.Action.PRESS,
            0, 0, source, 'a', false);

        source[0] = 0;
        byte[] first = event.getUtf8();
        first[0] = 0;

        assertEquals("😀", new String(event.getUtf8(), StandardCharsets.UTF_8));
        assertEquals(4, event.getUtf8().length);
        assertEquals(TerminalKeyEvent.Key.A, event.key);
        assertEquals(TerminalKeyEvent.Action.PRESS, event.action);
        assertEquals('a', event.unshiftedCodepoint);
        assertFalse(event.composing);
    }

    public void testRejectsInvalidUtf8AndFields() {
        assertThrowsIllegalArgument(new Runnable() {
            @Override public void run() {
                new TerminalKeyEvent(TerminalKeyEvent.Key.A, TerminalKeyEvent.Action.PRESS,
                    0, 0, new byte[]{(byte) 0xFF}, 0, false);
            }
        });
        assertThrowsIllegalArgument(new Runnable() {
            @Override public void run() {
                new TerminalKeyEvent(TerminalKeyEvent.Key.A, TerminalKeyEvent.Action.PRESS,
                    0, 0, new byte[]{(byte) 0xED, (byte) 0xA0, (byte) 0x80}, 0, false);
            }
        });
        assertThrowsIllegalArgument(new Runnable() {
            @Override public void run() {
                new TerminalKeyEvent(null, TerminalKeyEvent.Action.PRESS,
                    0, 0, new byte[0], 0, false);
            }
        });
        assertThrowsIllegalArgument(new Runnable() {
            @Override public void run() {
                new TerminalKeyEvent(TerminalKeyEvent.Key.A, null,
                    0, 0, new byte[0], 0, false);
            }
        });
        assertThrowsIllegalArgument(new Runnable() {
            @Override public void run() {
                new TerminalKeyEvent(TerminalKeyEvent.Key.A, TerminalKeyEvent.Action.PRESS,
                    0, 0, null, 0, false);
            }
        });
        assertThrowsIllegalArgument(new Runnable() {
            @Override public void run() {
                new TerminalKeyEvent(TerminalKeyEvent.Key.A, TerminalKeyEvent.Action.PRESS,
                    0, 0, new byte[0], 0xD800, false);
            }
        });
        assertThrowsIllegalArgument(new Runnable() {
            @Override public void run() {
                new TerminalKeyEvent(TerminalKeyEvent.Key.A, TerminalKeyEvent.Action.PRESS,
                    0, 0, new byte[0], 0x110000, false);
            }
        });
    }

    public void testModifierConstantsMatchNativeBitLayout() {
        assertEquals(1 << 0, TerminalKeyEvent.MOD_SHIFT);
        assertEquals(1 << 1, TerminalKeyEvent.MOD_CTRL);
        assertEquals(1 << 2, TerminalKeyEvent.MOD_ALT);
        assertEquals(1 << 3, TerminalKeyEvent.MOD_SUPER);
        assertEquals(1 << 4, TerminalKeyEvent.MOD_CAPS_LOCK);
        assertEquals(1 << 5, TerminalKeyEvent.MOD_NUM_LOCK);
        assertEquals(1 << 6, TerminalKeyEvent.MOD_SHIFT_SIDE);
        assertEquals(1 << 7, TerminalKeyEvent.MOD_CTRL_SIDE);
        assertEquals(1 << 8, TerminalKeyEvent.MOD_ALT_SIDE);
        assertEquals(1 << 9, TerminalKeyEvent.MOD_SUPER_SIDE);
        assertEquals((1 << 10) - 1, TerminalKeyEvent.MOD_MASK);
        assertEquals(TerminalKeyEvent.Key.UNIDENTIFIED, TerminalKeyEvent.Key.values()[0]);
    }

    private static void assertThrowsIllegalArgument(Runnable runnable) {
        try {
            runnable.run();
            fail("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // expected
        }
    }
}
