package com.termux.app.terminal.io;

import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;

import org.junit.Assert;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;

public class KeyboardShortcutTest {

    private static final KeyboardShortcut CTRL_T = new KeyboardShortcut('t', false,
        TermuxPropertyConstants.ACTION_SHORTCUT_CREATE_SESSION);
    private static final KeyboardShortcut CTRL_SHIFT_T = new KeyboardShortcut('t', true,
        TermuxPropertyConstants.ACTION_SHORTCUT_NEXT_SESSION);

    @Test
    public void requiresExactModifiersAndIgnoresLetterCase() {
        Assert.assertTrue(CTRL_T.matches('t', true, false, false));
        Assert.assertTrue(CTRL_T.matches('T', true, false, false));
        Assert.assertFalse(CTRL_T.matches('t', false, false, false));
        Assert.assertFalse(CTRL_T.matches('t', true, true, false));
        Assert.assertFalse(CTRL_T.matches('t', true, false, true));

        Assert.assertTrue(CTRL_SHIFT_T.matches('t', true, true, false));
        Assert.assertTrue(CTRL_SHIFT_T.matches('T', true, true, false));
        Assert.assertFalse(CTRL_SHIFT_T.matches('t', true, false, false));
        Assert.assertFalse(CTRL_SHIFT_T.matches('t', false, true, false));
        Assert.assertFalse(CTRL_SHIFT_T.matches('t', true, true, true));
    }

    @Test
    public void findsMatchingShortcutByModifiers() {
        List<KeyboardShortcut> shortcuts = Arrays.asList(CTRL_T, CTRL_SHIFT_T);
        Assert.assertSame(CTRL_T, KeyboardShortcut.find(shortcuts, 'T', true, false, false));
        Assert.assertSame(CTRL_SHIFT_T, KeyboardShortcut.find(shortcuts, 'T', true, true, false));
        Assert.assertNull(KeyboardShortcut.find(shortcuts, 'u', true, true, false));
        Assert.assertNull(KeyboardShortcut.find(shortcuts, 't', true, true, true));
        Assert.assertNull(KeyboardShortcut.find(null, 't', true, false, false));
        Assert.assertNull(KeyboardShortcut.find(shortcuts, -1, true, false, false));
    }

    @Test
    public void matchesShiftedDigitShortcuts() {
        KeyboardShortcut ctrlShiftOne = new KeyboardShortcut('1', true,
            TermuxPropertyConstants.ACTION_SHORTCUT_KILL_SESSION);
        Assert.assertTrue(ctrlShiftOne.matches('1', true, true, false));
        Assert.assertFalse(ctrlShiftOne.matches('1', true, false, false));
        Assert.assertFalse(ctrlShiftOne.matches('1', true, true, true));
    }

    @Test
    public void matchesShiftedPunctuationForKeyNames() {
        KeyboardShortcut increase = new KeyboardShortcut('=', true,
            TermuxPropertyConstants.ACTION_SHORTCUT_FONT_SIZE_INCREASE);
        Assert.assertTrue(increase.matches('=', true, true, false));
        Assert.assertTrue(increase.matches('+', true, true, false));
        Assert.assertFalse(increase.matches('=', true, false, false));
        Assert.assertFalse(increase.matches('=', true, true, true));

        KeyboardShortcut decrease = new KeyboardShortcut('-', true,
            TermuxPropertyConstants.ACTION_SHORTCUT_FONT_SIZE_DECREASE);
        Assert.assertTrue(decrease.matches('-', true, true, false));
        Assert.assertTrue(decrease.matches('_', true, true, false));
        Assert.assertFalse(decrease.matches('_', true, false, false));
    }

    @Test
    public void matchesBackspaceCodePoint() {
        KeyboardShortcut reset = new KeyboardShortcut(
            TermuxPropertyConstants.SHORTCUT_KEY_BACKSPACE_CODEPOINT, true,
            TermuxPropertyConstants.ACTION_SHORTCUT_FONT_SIZE_RESET);
        Assert.assertTrue(reset.matches(127, true, true, false));
        Assert.assertTrue(reset.matches('\b', true, true, false));
        Assert.assertFalse(reset.matches(127, true, false, false));
        Assert.assertFalse(reset.matches('h', true, true, false));
    }

}
