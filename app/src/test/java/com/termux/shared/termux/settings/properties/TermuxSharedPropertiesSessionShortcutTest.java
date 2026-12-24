package com.termux.shared.termux.settings.properties;

import com.termux.shared.termux.settings.properties.TermuxSharedProperties.SessionShortcut;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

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
    public void rejectsUnsupportedShortcutFormats() {
        for (String value : new String[]{
            null, "", "t", "Ctrl", "Shift+t", "Alt+t", "Ctrl+Alt+t", "Ctrl+Shift+Alt+t",
            "Ctrl+", "Ctrl+Shift+", "Ctrl+tt", "Ctrl+Shift+tt", "Ctrl+Shift+Shift+t"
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
