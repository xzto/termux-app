package com.termux.terminal;

import java.util.List;

import junit.framework.TestCase;

public class TerminalKeyRemapTest extends TestCase {

    public void testParsesKeyAndActionMappings() {
        List<TerminalKeyRemap.Mapping> mappings = TerminalKeyRemap.parse(
            "ctrl+backspace=alt+backspace, ctrl+shift+c=copy, CTRL+SHIFT+V = PASTE");
        assertEquals(3, mappings.size());

        TerminalKeyRemap.Mapping backspace = mappings.get(0);
        assertEquals(TerminalKeyEvent.Key.BACKSPACE, backspace.sourceKey);
        assertEquals(TerminalKeyEvent.MOD_CTRL, backspace.sourceMods);
        assertEquals(TerminalKeyEvent.Key.BACKSPACE, backspace.targetKey);
        assertEquals(TerminalKeyEvent.MOD_ALT, backspace.targetMods);
        assertFalse(backspace.isAction());

        TerminalKeyRemap.Mapping copy = mappings.get(1);
        assertEquals(TerminalKeyEvent.Key.C, copy.sourceKey);
        assertEquals(TerminalKeyEvent.MOD_CTRL | TerminalKeyEvent.MOD_SHIFT, copy.sourceMods);
        assertTrue(copy.isAction());
        assertEquals(TerminalKeyRemap.Action.COPY, copy.action);

        TerminalKeyRemap.Mapping paste = mappings.get(2);
        assertEquals(TerminalKeyEvent.Key.V, paste.sourceKey);
        assertTrue(paste.isAction());
        assertEquals(TerminalKeyRemap.Action.PASTE, paste.action);

        assertEquals(backspace, mappings.get(0));
        assertEquals(backspace.hashCode(), mappings.get(0).hashCode());
    }

    public void testParsesNamedKeysAndAliases() {
        List<TerminalKeyRemap.Mapping> mappings = TerminalKeyRemap.parse(
            "shift+tab=escape, ctrl+page-up=page-down, alt+arrow-left=home, ctrl+del=f12");
        assertEquals(TerminalKeyEvent.Key.TAB, mappings.get(0).sourceKey);
        assertEquals(TerminalKeyEvent.Key.ESCAPE, mappings.get(0).targetKey);
        assertEquals(TerminalKeyEvent.Key.PAGE_UP, mappings.get(1).sourceKey);
        assertEquals(TerminalKeyEvent.Key.PAGE_DOWN, mappings.get(1).targetKey);
        assertEquals(TerminalKeyEvent.Key.ARROW_LEFT, mappings.get(2).sourceKey);
        assertEquals(TerminalKeyEvent.Key.HOME, mappings.get(2).targetKey);
        assertEquals(TerminalKeyEvent.Key.DELETE, mappings.get(3).sourceKey);
        assertEquals(TerminalKeyEvent.Key.F12, mappings.get(3).targetKey);
    }

    public void testParsesNewlineSeparatedMappingsAndKeepsCommaCompatibility() {
        List<TerminalKeyRemap.Mapping> mappings = TerminalKeyRemap.parse(
            "ctrl+backspace=alt+backspace\n  ctrl+shift+c=copy  \r\nctrl+shift+v=paste");
        assertEquals(3, mappings.size());
        assertEquals(TerminalKeyEvent.Key.BACKSPACE, mappings.get(0).sourceKey);
        assertEquals(TerminalKeyEvent.MOD_ALT, mappings.get(0).targetMods);
        assertEquals(TerminalKeyRemap.Action.COPY, mappings.get(1).action);
        assertEquals(TerminalKeyRemap.Action.PASTE, mappings.get(2).action);

        assertEquals(mappings, TerminalKeyRemap.parse(
            "ctrl+backspace=alt+backspace, ctrl+shift+c=copy, ctrl+shift+v=paste"));
    }

    public void testAbsentEmptyAndDisabledMeanNoRemaps() {
        assertTrue(TerminalKeyRemap.parse(null).isEmpty());
        assertTrue(TerminalKeyRemap.parse("").isEmpty());
        assertTrue(TerminalKeyRemap.parse("   ").isEmpty());
        assertTrue(TerminalKeyRemap.parse("disabled").isEmpty());
        assertTrue(TerminalKeyRemap.parse(" DISABLED ").isEmpty());
        assertTrue(TerminalKeyRemap.isDisabled(null));
        assertTrue(TerminalKeyRemap.isDisabled("disabled"));
        assertFalse(TerminalKeyRemap.isDisabled("ctrl+backspace=alt+backspace"));
    }

    public void testRejectsInvalidSyntaxAndModifiers() {
        String[] invalid = {
            "ctrl+", "=alt+backspace", "ctrl+backspace=", "ctrl+backspace=alt+backspace=extra",
            "ctrl+backspace", "ctrl+unknown=alt+backspace", "ctrl+ctrl+backspace=alt+backspace",
            "ctrl+meta+a=alt+b", "ctrl+backspace=ctrl+ctrl+alt+space", "backspace=alt+unknown",
            "ctrl+shift+copy=alt+backspace", "ctrl+shift+c=ctrl+copy", "ctrl+backspace=alt+backspace,",
            "ctrl+a=alt+b,ctrl+a=alt+c", "ctrl + backspace=alt+backspace",
            "ctrl+backspace=alt + backspace", "ctrl + shift + c=copy"
        };
        for (String value : invalid) {
            try {
                TerminalKeyRemap.parse(value);
                fail("Expected rejection for " + value);
            } catch (IllegalArgumentException expected) {
                // Expected.
            }
        }
        for (String value : new String[]{
            "\nctrl+backspace=alt+backspace",
            "ctrl+backspace=alt+backspace\n",
            "ctrl+backspace=alt+backspace\n\nctrl+shift+c=copy",
            "ctrl+backspace=alt+backspace\nctrl+backspace=alt+delete",
            "ctrl+backspace=alt+backspace\r\n\r\nctrl+shift+c=copy"
        }) {
            try {
                TerminalKeyRemap.parse(value);
                fail("Expected rejection for " + value);
            } catch (IllegalArgumentException expected) {
                // Expected.
            }
        }
    }

    public void testRejectsShiftedDigitTargets() {
        for (int digit = 0; digit <= 9; digit++) {
            String value = "ctrl+a=shift+" + digit;
            try {
                TerminalKeyRemap.parse(value);
                fail("Expected shifted digit target rejection for " + value);
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage().contains("shift+digit"));
            }
        }
        assertEquals(TerminalKeyEvent.Key.A,
            TerminalKeyRemap.parse("ctrl+a=shift+a").get(0).sourceKey);
        assertEquals(TerminalKeyEvent.MOD_SHIFT,
            TerminalKeyRemap.parse("ctrl+a=shift+a").get(0).targetMods);
    }

    public void testRejectsTooManyMappings() {
        for (String separator : new String[]{",", "\n"}) {
            StringBuilder value = new StringBuilder();
            for (int i = 0; i < TerminalKeyRemap.MAX_MAPPINGS + 1; i++) {
                if (i > 0) value.append(separator);
                value.append("ctrl+").append("f").append((i % 12) + 1).append("=alt+backspace");
            }
            try {
                TerminalKeyRemap.parse(value.toString());
                fail("Expected mapping limit rejection for separator " + separator);
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage().contains("at most"));
            }
        }
    }

    public void testAllowsWhitespaceAroundEqualsOnly() {
        List<TerminalKeyRemap.Mapping> mappings = TerminalKeyRemap.parse(
            "  ctrl+backspace = alt+backspace  \n ctrl+shift+c = copy ");
        assertEquals(2, mappings.size());
        assertEquals(TerminalKeyEvent.Key.BACKSPACE, mappings.get(0).sourceKey);
        assertEquals(TerminalKeyEvent.MOD_ALT, mappings.get(0).targetMods);
        assertEquals(TerminalKeyRemap.Action.COPY, mappings.get(1).action);
    }

    public void testFindsExactSourceKeyAndModifiers() {
        List<TerminalKeyRemap.Mapping> mappings = TerminalKeyRemap.parse("ctrl+backspace=alt+backspace");
        TerminalKeyRemap.Mapping match = TerminalKeyRemap.find(mappings,
            TerminalKeyEvent.Key.BACKSPACE, TerminalKeyEvent.MOD_CTRL);
        assertNotNull(match);
        assertEquals(TerminalKeyEvent.Key.BACKSPACE, match.targetKey);

        assertNull(TerminalKeyRemap.find(mappings, TerminalKeyEvent.Key.BACKSPACE, 0));
        assertNull(TerminalKeyRemap.find(mappings, TerminalKeyEvent.Key.BACKSPACE,
            TerminalKeyEvent.MOD_CTRL | TerminalKeyEvent.MOD_SHIFT));
        assertNull(TerminalKeyRemap.find(mappings, TerminalKeyEvent.Key.DELETE, TerminalKeyEvent.MOD_CTRL));
        assertNull(TerminalKeyRemap.find(mappings, null, TerminalKeyEvent.MOD_CTRL));
    }

}
