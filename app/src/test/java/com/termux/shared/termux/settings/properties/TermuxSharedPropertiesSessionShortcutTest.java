package com.termux.shared.termux.settings.properties;

import com.termux.shared.termux.settings.properties.TermuxSharedProperties.SessionShortcut;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

@RunWith(RobolectricTestRunner.class)
public class TermuxSharedPropertiesSessionShortcutTest {

    @Test
    public void parsesLegacyCtrlShortcut() {
        SessionShortcut shortcut = TermuxSharedProperties.parseSessionShortcut("test", " Ctrl+T ");
        Assert.assertNotNull(shortcut);
        Assert.assertEquals('t', shortcut.codePoint);
        Assert.assertFalse(shortcut.shiftRequired);
    }

    @Test
    public void parsesSessionManagerCtrlShiftS() {
        SessionShortcut shortcut = TermuxSharedProperties.parseSessionShortcut(
            TermuxPropertyConstants.KEY_SHORTCUT_SESSION_MANAGER, "Ctrl+Shift+S");
        Assert.assertNotNull(shortcut);
        Assert.assertEquals('s', shortcut.codePoint);
        Assert.assertTrue(shortcut.shiftRequired);
    }

    @Test
    public void parsesCtrlShiftShortcutCaseInsensitively() {
        for (String value : new String[]{"Ctrl+Shift+T", "ctrl+shift+t", "CTRL + SHIFT + t"}) {
            SessionShortcut shortcut = TermuxSharedProperties.parseSessionShortcut("test", value);
            Assert.assertNotNull(value, shortcut);
            Assert.assertEquals('t', shortcut.codePoint);
            Assert.assertTrue(value, shortcut.shiftRequired);
        }
    }

    @Test
    public void parsesKillSessionAndDigitShortcuts() {
        SessionShortcut kill = TermuxSharedProperties.parseSessionShortcut(
            TermuxPropertyConstants.KEY_SHORTCUT_KILL_SESSION, "Ctrl+Shift+Q");
        Assert.assertNotNull(kill);
        Assert.assertEquals('q', kill.codePoint);
        Assert.assertTrue(kill.shiftRequired);

        SessionShortcut digit = TermuxSharedProperties.parseSessionShortcut("test", "Ctrl+Shift+1");
        Assert.assertNotNull(digit);
        Assert.assertEquals('1', digit.codePoint);
        Assert.assertTrue(digit.shiftRequired);
    }

    @Test
    public void treatsEmptyAndDisabledValuesAsDisabled() {
        for (String key : new String[]{
            TermuxPropertyConstants.KEY_SHORTCUT_CREATE_SESSION,
            TermuxPropertyConstants.KEY_SHORTCUT_SELECT_SESSION_1
        }) {
            for (String value : new String[]{"", "   ", "disabled", "DISABLED"}) {
                Assert.assertNull(key + "=" + value,
                    TermuxSharedProperties.parseSessionShortcut(key, value));
                Assert.assertTrue(value, TermuxSharedProperties.isSessionShortcutDisabled(value));
            }
        }
        Assert.assertFalse(TermuxSharedProperties.isSessionShortcutDisabled(null));
        Assert.assertFalse(TermuxSharedProperties.isSessionShortcutDisabled("Ctrl+Shift+1"));
    }

    @Test
    public void absentSessionShortcutsAreNotBound() {
        for (int digit = 0; digit <= 9; digit++) {
            String key = TermuxPropertyConstants.KEY_SHORTCUT_SELECT_SESSION_PREFIX + digit;
            Assert.assertNull(key, TermuxSharedProperties.parseSessionShortcut(key, null));
            Assert.assertNull(key, TermuxSharedProperties.getCodePointForSessionShortcuts(key, null));
        }
        for (String key : new String[]{
            TermuxPropertyConstants.KEY_SHORTCUT_CREATE_SESSION,
            TermuxPropertyConstants.KEY_SHORTCUT_NEXT_SESSION,
            TermuxPropertyConstants.KEY_SHORTCUT_PREVIOUS_SESSION,
            TermuxPropertyConstants.KEY_SHORTCUT_RENAME_SESSION,
            TermuxPropertyConstants.KEY_SHORTCUT_SESSION_MANAGER,
            TermuxPropertyConstants.KEY_SHORTCUT_KILL_SESSION,
            TermuxPropertyConstants.KEY_SHORTCUT_FONT_SIZE_INCREASE,
            TermuxPropertyConstants.KEY_SHORTCUT_FONT_SIZE_DECREASE,
            TermuxPropertyConstants.KEY_SHORTCUT_FONT_SIZE_RESET
        }) {
            Assert.assertNull(key, TermuxSharedProperties.parseSessionShortcut(key, null));
        }
    }

    @Test
    public void parsesKittyNamedFontSizeKeys() {
        SessionShortcut increase = TermuxSharedProperties.parseSessionShortcut(
            TermuxPropertyConstants.KEY_SHORTCUT_FONT_SIZE_INCREASE, "Ctrl+Shift+Equal");
        Assert.assertNotNull(increase);
        Assert.assertEquals('=', increase.codePoint);
        Assert.assertTrue(increase.shiftRequired);

        SessionShortcut symbol = TermuxSharedProperties.parseSessionShortcut(
            TermuxPropertyConstants.KEY_SHORTCUT_FONT_SIZE_INCREASE, "Ctrl+Shift+=");
        Assert.assertNotNull(symbol);
        Assert.assertEquals('=', symbol.codePoint);
        Assert.assertTrue(symbol.shiftRequired);

        SessionShortcut plus = TermuxSharedProperties.parseSessionShortcut(
            TermuxPropertyConstants.KEY_SHORTCUT_FONT_SIZE_INCREASE, "Ctrl+Shift+Plus");
        Assert.assertNotNull(plus);
        Assert.assertEquals('=', plus.codePoint);
        Assert.assertTrue(plus.shiftRequired);

        SessionShortcut decrease = TermuxSharedProperties.parseSessionShortcut(
            TermuxPropertyConstants.KEY_SHORTCUT_FONT_SIZE_DECREASE, "Ctrl+Shift+Minus");
        Assert.assertNotNull(decrease);
        Assert.assertEquals('-', decrease.codePoint);

        SessionShortcut reset = TermuxSharedProperties.parseSessionShortcut(
            TermuxPropertyConstants.KEY_SHORTCUT_FONT_SIZE_RESET, "Ctrl+Shift+Backspace");
        Assert.assertNotNull(reset);
        Assert.assertEquals(TermuxPropertyConstants.SHORTCUT_KEY_BACKSPACE_CODEPOINT, reset.codePoint);
        Assert.assertTrue(reset.shiftRequired);
    }

    @Test
    public void namedPlusImpliesShift() {
        SessionShortcut plus = TermuxSharedProperties.parseSessionShortcut(
            TermuxPropertyConstants.KEY_SHORTCUT_FONT_SIZE_INCREASE, "Ctrl+Plus");
        Assert.assertNotNull(plus);
        Assert.assertEquals('=', plus.codePoint);
        Assert.assertTrue(plus.shiftRequired);

        SessionShortcut equal = TermuxSharedProperties.parseSessionShortcut(
            TermuxPropertyConstants.KEY_SHORTCUT_FONT_SIZE_INCREASE, "Ctrl+Equal");
        Assert.assertNotNull(equal);
        Assert.assertEquals('=', equal.codePoint);
        Assert.assertFalse(equal.shiftRequired);

        Assert.assertNull(TermuxSharedProperties.parseSessionShortcut(
            TermuxPropertyConstants.KEY_SHORTCUT_FONT_SIZE_INCREASE, "Ctrl++"));
    }

    @Test
    public void convertsFontSizeShortcutInternalProperties() {
        Object increase = TermuxSharedProperties.getInternalTermuxPropertyValueFromValue(
            RuntimeEnvironment.getApplication(),
            TermuxPropertyConstants.KEY_SHORTCUT_FONT_SIZE_INCREASE, "Ctrl+Shift+Equal");
        Assert.assertTrue(increase instanceof Integer);
        Assert.assertEquals(Integer.valueOf('='), increase);

        Object decrease = TermuxSharedProperties.getInternalTermuxPropertyValueFromValue(
            RuntimeEnvironment.getApplication(),
            TermuxPropertyConstants.KEY_SHORTCUT_FONT_SIZE_DECREASE, "Ctrl+Shift+Minus");
        Assert.assertTrue(decrease instanceof Integer);
        Assert.assertEquals(Integer.valueOf('-'), decrease);

        Object reset = TermuxSharedProperties.getInternalTermuxPropertyValueFromValue(
            RuntimeEnvironment.getApplication(),
            TermuxPropertyConstants.KEY_SHORTCUT_FONT_SIZE_RESET, "Ctrl+Shift+Backspace");
        Assert.assertTrue(reset instanceof Integer);
        Assert.assertEquals(Integer.valueOf(TermuxPropertyConstants.SHORTCUT_KEY_BACKSPACE_CODEPOINT), reset);

        Assert.assertNull(TermuxSharedProperties.getInternalTermuxPropertyValueFromValue(
            RuntimeEnvironment.getApplication(),
            TermuxPropertyConstants.KEY_SHORTCUT_FONT_SIZE_INCREASE, "Ctrl+Shift+Unknown"));

        Assert.assertEquals(Integer.valueOf('='),
            TermuxSharedProperties.getCodePointForSessionShortcuts(
                TermuxPropertyConstants.KEY_SHORTCUT_FONT_SIZE_INCREASE, "Ctrl+Shift+Equal"));
        Assert.assertEquals(Integer.valueOf('-'),
            TermuxSharedProperties.getCodePointForSessionShortcuts(
                TermuxPropertyConstants.KEY_SHORTCUT_FONT_SIZE_DECREASE, "Ctrl+Shift+Minus"));
        Assert.assertEquals(Integer.valueOf(TermuxPropertyConstants.SHORTCUT_KEY_BACKSPACE_CODEPOINT),
            TermuxSharedProperties.getCodePointForSessionShortcuts(
                TermuxPropertyConstants.KEY_SHORTCUT_FONT_SIZE_RESET, "Ctrl+Shift+Backspace"));
    }

    @Test
    public void parsesReboundSelectSessionShortcuts() {
        SessionShortcut rebound = TermuxSharedProperties.parseSessionShortcut(
            TermuxPropertyConstants.KEY_SHORTCUT_SELECT_SESSION_1, "Ctrl+k");
        Assert.assertNotNull(rebound);
        Assert.assertEquals('k', rebound.codePoint);
        Assert.assertFalse(rebound.shiftRequired);

        SessionShortcut zero = TermuxSharedProperties.parseSessionShortcut(
            TermuxPropertyConstants.KEY_SHORTCUT_SELECT_SESSION_0, "Ctrl+Shift+M");
        Assert.assertNotNull(zero);
        Assert.assertEquals('m', zero.codePoint);
        Assert.assertTrue(zero.shiftRequired);
    }

    @Test
    public void rejectsUnsupportedShortcutFormats() {
        for (String value : new String[]{
            null, "", "t", "Ctrl", "Shift+t", "Alt+t", "Ctrl+Alt+t", "Ctrl+Shift+Alt+t",
            "Ctrl+", "Ctrl+Shift+", "Ctrl+tt", "Ctrl+Shift+tt", "Ctrl+Shift+Shift+t",
            "Ctrl+Shift+Unknown", "Ctrl+Shift+Foo"
        }) {
            Assert.assertNull(String.valueOf(value),
                TermuxSharedProperties.parseSessionShortcut("test", value));
        }
    }

    @Test
    public void codePointLookupRemainsCompatibleForBothFormats() {
        Assert.assertEquals(Integer.valueOf('t'),
            TermuxSharedProperties.getCodePointForSessionShortcuts("test", "Ctrl+t"));
        Assert.assertEquals(Integer.valueOf('t'),
            TermuxSharedProperties.getCodePointForSessionShortcuts("test", "Ctrl+Shift+t"));
        Assert.assertNull(TermuxSharedProperties.getCodePointForSessionShortcuts("test", "Ctrl+Alt+t"));
    }

}
