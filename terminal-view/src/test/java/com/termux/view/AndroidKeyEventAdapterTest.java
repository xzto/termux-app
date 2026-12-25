package com.termux.view;

import android.view.KeyCharacterMap;
import android.view.KeyEvent;

import com.termux.terminal.TerminalKeyEvent;

import junit.framework.TestCase;

public class AndroidKeyEventAdapterTest extends TestCase {

    public void testKeyCodeMappingCoversAndroidKeys() {
        assertEquals(TerminalKeyEvent.Key.A, AndroidKeyEventAdapter.mapKeyCode(KeyEvent.KEYCODE_A, false));
        assertEquals(TerminalKeyEvent.Key.Z, AndroidKeyEventAdapter.mapKeyCode(KeyEvent.KEYCODE_Z, false));
        assertEquals(TerminalKeyEvent.Key.DIGIT_0, AndroidKeyEventAdapter.mapKeyCode(KeyEvent.KEYCODE_0, false));
        assertEquals(TerminalKeyEvent.Key.BACKQUOTE, AndroidKeyEventAdapter.mapKeyCode(KeyEvent.KEYCODE_GRAVE, false));
        assertEquals(TerminalKeyEvent.Key.QUOTE, AndroidKeyEventAdapter.mapKeyCode(KeyEvent.KEYCODE_APOSTROPHE, false));
        assertEquals(TerminalKeyEvent.Key.BACKSPACE, AndroidKeyEventAdapter.mapKeyCode(KeyEvent.KEYCODE_DEL, false));
        assertEquals(TerminalKeyEvent.Key.DELETE, AndroidKeyEventAdapter.mapKeyCode(KeyEvent.KEYCODE_FORWARD_DEL, false));
        assertEquals(TerminalKeyEvent.Key.ENTER, AndroidKeyEventAdapter.mapKeyCode(KeyEvent.KEYCODE_ENTER, false));
        assertEquals(TerminalKeyEvent.Key.NUMPAD_ENTER, AndroidKeyEventAdapter.mapKeyCode(KeyEvent.KEYCODE_NUMPAD_ENTER, false));
        assertEquals(TerminalKeyEvent.Key.NUMPAD_DECIMAL, AndroidKeyEventAdapter.mapKeyCode(KeyEvent.KEYCODE_NUMPAD_DOT, false));
        assertEquals(TerminalKeyEvent.Key.ARROW_UP, AndroidKeyEventAdapter.mapKeyCode(KeyEvent.KEYCODE_DPAD_UP, false));
        assertEquals(TerminalKeyEvent.Key.F5, AndroidKeyEventAdapter.mapKeyCode(KeyEvent.KEYCODE_F5, false));
        assertEquals(TerminalKeyEvent.Key.PRINT_SCREEN, AndroidKeyEventAdapter.mapKeyCode(KeyEvent.KEYCODE_SYSRQ, false));
        assertEquals(TerminalKeyEvent.Key.UNIDENTIFIED, AndroidKeyEventAdapter.mapKeyCode(KeyEvent.KEYCODE_AT, false));
    }

    public void testBackMapsToEscapeOnlyWhenConfigured() {
        assertEquals(TerminalKeyEvent.Key.ESCAPE, AndroidKeyEventAdapter.mapKeyCode(KeyEvent.KEYCODE_BACK, true));
        assertEquals(TerminalKeyEvent.Key.UNIDENTIFIED, AndroidKeyEventAdapter.mapKeyCode(KeyEvent.KEYCODE_BACK, false));
        assertEquals(TerminalKeyEvent.Key.ESCAPE, AndroidKeyEventAdapter.mapKeyCode(KeyEvent.KEYCODE_ESCAPE, false));
    }

    public void testModifiersMapSidesAndStickyAsLeft() {
        assertEquals(0, AndroidKeyEventAdapter.mapModifiers(0, false, false, false));

        assertEquals(TerminalKeyEvent.MOD_SHIFT,
            AndroidKeyEventAdapter.mapModifiers(KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON,
                false, false, false));
        assertEquals(TerminalKeyEvent.MOD_SHIFT | TerminalKeyEvent.MOD_SHIFT_SIDE,
            AndroidKeyEventAdapter.mapModifiers(KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_RIGHT_ON,
                false, false, false));
        assertEquals(TerminalKeyEvent.MOD_CTRL,
            AndroidKeyEventAdapter.mapModifiers(KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON,
                false, false, false));
        assertEquals(TerminalKeyEvent.MOD_CTRL | TerminalKeyEvent.MOD_CTRL_SIDE,
            AndroidKeyEventAdapter.mapModifiers(KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_RIGHT_ON,
                false, false, false));
        assertEquals(TerminalKeyEvent.MOD_ALT,
            AndroidKeyEventAdapter.mapModifiers(KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON,
                false, false, false));
        assertEquals(TerminalKeyEvent.MOD_ALT | TerminalKeyEvent.MOD_ALT_SIDE,
            AndroidKeyEventAdapter.mapModifiers(KeyEvent.META_ALT_ON | KeyEvent.META_ALT_RIGHT_ON,
                false, false, false));
        assertEquals(TerminalKeyEvent.MOD_SUPER,
            AndroidKeyEventAdapter.mapModifiers(KeyEvent.META_META_ON | KeyEvent.META_META_LEFT_ON,
                false, false, false));
        assertEquals(TerminalKeyEvent.MOD_SUPER | TerminalKeyEvent.MOD_SUPER_SIDE,
            AndroidKeyEventAdapter.mapModifiers(KeyEvent.META_META_ON | KeyEvent.META_META_RIGHT_ON,
                false, false, false));
        assertEquals(TerminalKeyEvent.MOD_CAPS_LOCK | TerminalKeyEvent.MOD_NUM_LOCK,
            AndroidKeyEventAdapter.mapModifiers(KeyEvent.META_CAPS_LOCK_ON | KeyEvent.META_NUM_LOCK_ON,
                false, false, false));

        assertEquals(TerminalKeyEvent.MOD_CTRL | TerminalKeyEvent.MOD_ALT | TerminalKeyEvent.MOD_SHIFT,
            AndroidKeyEventAdapter.mapModifiers(0, true, true, true));
        assertEquals(TerminalKeyEvent.MOD_SHIFT | TerminalKeyEvent.MOD_SHIFT_SIDE,
            AndroidKeyEventAdapter.mapModifiers(KeyEvent.META_SHIFT_RIGHT_ON, false, false, true));
    }

    public void testLayoutMetaExcludesBinderModifiers() {
        assertEquals(0, AndroidKeyEventAdapter.layoutMetaState(
            KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON, false, false));
        assertEquals(0, AndroidKeyEventAdapter.layoutMetaState(
            KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON, false, false));
        assertEquals(0, AndroidKeyEventAdapter.layoutMetaState(
            KeyEvent.META_META_ON | KeyEvent.META_META_LEFT_ON, false, false));
        assertEquals(KeyEvent.META_ALT_ON | KeyEvent.META_ALT_RIGHT_ON,
            AndroidKeyEventAdapter.layoutMetaState(KeyEvent.META_ALT_ON | KeyEvent.META_ALT_RIGHT_ON,
                false, false));
        assertEquals(KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON,
            AndroidKeyEventAdapter.layoutMetaState(0, true, false));
        assertEquals(KeyEvent.META_CAPS_LOCK_ON | KeyEvent.META_NUM_LOCK_ON | KeyEvent.META_FUNCTION_ON,
            AndroidKeyEventAdapter.layoutMetaState(KeyEvent.META_CAPS_LOCK_ON | KeyEvent.META_NUM_LOCK_ON, false, true));
    }

    public void testUnshiftedCodepointRejectsDeadKeysAndControls() {
        assertEquals('a', AndroidKeyEventAdapter.unshiftedCodepoint('a'));
        assertEquals(' ', AndroidKeyEventAdapter.unshiftedCodepoint(' '));
        assertEquals(0x10FFFF, AndroidKeyEventAdapter.unshiftedCodepoint(0x10FFFF));
        assertEquals(0, AndroidKeyEventAdapter.unshiftedCodepoint(KeyCharacterMap.COMBINING_ACCENT | 0xB4));
        assertEquals(0, AndroidKeyEventAdapter.unshiftedCodepoint('\n'));
        assertEquals(0, AndroidKeyEventAdapter.unshiftedCodepoint('\t'));
        assertEquals(0, AndroidKeyEventAdapter.unshiftedCodepoint(0x7F));
        assertEquals(0, AndroidKeyEventAdapter.unshiftedCodepoint(0));
        assertEquals(0, AndroidKeyEventAdapter.unshiftedCodepoint(0xD800));
        assertEquals(0, AndroidKeyEventAdapter.unshiftedCodepoint(0x110000));
    }

    public void testKeyCodeForTerminalKeyMapping() {
        assertEquals(KeyEvent.KEYCODE_DEL,
            AndroidKeyEventAdapter.keyCodeForTerminalKey(TerminalKeyEvent.Key.BACKSPACE));
        assertEquals(KeyEvent.KEYCODE_SPACE,
            AndroidKeyEventAdapter.keyCodeForTerminalKey(TerminalKeyEvent.Key.SPACE));
        assertEquals(KeyEvent.KEYCODE_A,
            AndroidKeyEventAdapter.keyCodeForTerminalKey(TerminalKeyEvent.Key.A));
        assertEquals(KeyEvent.KEYCODE_0,
            AndroidKeyEventAdapter.keyCodeForTerminalKey(TerminalKeyEvent.Key.DIGIT_0));
        assertEquals(KeyEvent.KEYCODE_DPAD_LEFT,
            AndroidKeyEventAdapter.keyCodeForTerminalKey(TerminalKeyEvent.Key.ARROW_LEFT));
        assertEquals(KeyEvent.KEYCODE_F12,
            AndroidKeyEventAdapter.keyCodeForTerminalKey(TerminalKeyEvent.Key.F12));
        assertEquals(0, AndroidKeyEventAdapter.keyCodeForTerminalKey(TerminalKeyEvent.Key.UNIDENTIFIED));
        assertEquals(0, AndroidKeyEventAdapter.keyCodeForTerminalKey(null));
    }

    public void testPrintableCharExtraKeyMapping() {
        assertEquals(KeyEvent.KEYCODE_A, AndroidKeyEventAdapter.keyCodeForPrintableChar('a'));
        assertEquals(KeyEvent.KEYCODE_A, AndroidKeyEventAdapter.keyCodeForPrintableChar('A'));
        assertEquals(KeyEvent.KEYCODE_0, AndroidKeyEventAdapter.keyCodeForPrintableChar('0'));
        assertEquals(KeyEvent.KEYCODE_SLASH, AndroidKeyEventAdapter.keyCodeForPrintableChar('/'));
        assertEquals(KeyEvent.KEYCODE_SLASH, AndroidKeyEventAdapter.keyCodeForPrintableChar('?'));
        assertEquals(KeyEvent.KEYCODE_EQUALS, AndroidKeyEventAdapter.keyCodeForPrintableChar('+'));
        assertEquals(0, AndroidKeyEventAdapter.keyCodeForPrintableChar(0x2192));
        assertTrue(AndroidKeyEventAdapter.printableCharNeedsShift('?'));
        assertTrue(AndroidKeyEventAdapter.printableCharNeedsShift('+'));
        assertFalse(AndroidKeyEventAdapter.printableCharNeedsShift('a'));
        assertFalse(AndroidKeyEventAdapter.printableCharNeedsShift('A'));
        assertFalse(AndroidKeyEventAdapter.printableCharNeedsShift(0x2192));
    }

    public void testNullEventIsNotConsumed() {
        AndroidKeyEventAdapter adapter = new AndroidKeyEventAdapter();
        assertNull(adapter.map(null, false, false, false, false, false));
    }

    public void testBluetoothNormalizationOnlyForPhysicalKeyboards() {
        assertEquals(0x7E, AndroidKeyEventAdapter.normalizeCodePoint(1, 0x02DC));
        assertEquals(0x60, AndroidKeyEventAdapter.normalizeCodePoint(1, 0x02CB));
        assertEquals(0x5E, AndroidKeyEventAdapter.normalizeCodePoint(1, 0x02C6));
        assertEquals(0x02DC, AndroidKeyEventAdapter.normalizeCodePoint(0, 0x02DC));
        assertEquals(0x02CB, AndroidKeyEventAdapter.normalizeCodePoint(-1, 0x02CB));
    }
}
