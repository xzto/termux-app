package com.termux.terminal;

import junit.framework.TestCase;

import java.util.Arrays;

import static org.junit.Assert.assertThrows;

public class SessionFrameTest extends TestCase {
    public void testCopiedTextCursorAndCells() {
        int[] words = {2, 1, 1, 0, 1, 17, 2, 2, 3, -1, 0x01000002,
                       19, 0, 0, 0, -1, -1, 0x1f600, 0x301};
        SessionFrame frame = new SessionFrame(words);
        Arrays.fill(words, 0);
        assertEquals(2, frame.getColumns());
        assertEquals(1, frame.getRows());
        assertEquals(1, frame.getCursorColumn());
        assertEquals(0, frame.getCursorRow());
        assertTrue(frame.isCursorVisible());
        assertEquals("\ud83d\ude00\u0301", frame.getText(0, 0));
        assertEquals("", frame.getText(1, 0));
        assertEquals(2, frame.getWidth(0, 0));
        assertEquals(3, frame.getFlags(0, 0));
        assertEquals(-1, frame.getForeground(0, 0));
        assertEquals(0x01000002, frame.getBackground(0, 0));
        assertThrows(IndexOutOfBoundsException.class, () -> frame.getText(2, 0));
        assertThrows(IndexOutOfBoundsException.class, () -> frame.getWidth(0, -1));
    }

    public void testEmptyCellAndNextRowShareOffset() {
        int[] words = {1, 2, 0, 1, 0, 17, 0, 1, 0, -1, -1,
                       17, 1, 1, 0, 0xffffff, 0x010000ff, 'X'};
        SessionFrame frame = new SessionFrame(words);
        assertFalse(frame.isCursorVisible());
        assertEquals("", frame.getText(0, 0));
        assertEquals("X", frame.getText(0, 1));
        assertEquals(0xffffff, frame.getForeground(0, 1));
        assertEquals(0x010000ff, frame.getBackground(0, 1));
    }

    public void testRejectsGapsOverlapsAndTrailingText() {
        int[] words = {2, 1, 0, 0, 1, 17, 1, 1, 0, -1, -1,
                       18, 1, 1, 0, -1, -1, 'A', 'B', 'C'};
        assertInvalid(words);
        words[11] = 19;
        assertInvalid(words);
        words[11] = 17;
        words[12] = 3;
        assertInvalid(words);
    }

    public void testAggregatePayloadLimit() {
        int[] words = Arrays.copyOf(new int[]{1, 1, 0, 0, 1, 11, 260, 1, 0, -1, -1}, 11 + 260);
        words[11] = 'a';
        Arrays.fill(words, 12, words.length, 0x301);
        assertEquals(260, new SessionFrame(words).getText(0, 0).length());
        words[6]++;
        assertInvalid(Arrays.copyOf(words, words.length + 1));
    }

    public void testRejectsMalformedFrames() {
        assertInvalid(null);
        assertInvalid(new int[4]);
        assertInvalid(new int[]{1, 1, 0, 0, 1});
        assertInvalidWord(0, 0);
        assertInvalidWord(1, 513);
        assertInvalidWord(2, 1);
        assertInvalidWord(3, -1);
        assertInvalidWord(4, 2);
        assertInvalidWord(5, Integer.MAX_VALUE);
        assertInvalidWord(6, Integer.MAX_VALUE);
        assertInvalidWord(6, -1);
        assertInvalidWord(7, 3);
        assertInvalidWord(9, 0x01000100);
        assertInvalidWord(10, -2);
        assertInvalidWord(11, 0xd800);
        assertInvalidWord(11, 0x110000);
        assertInvalidWord(11, -1);
    }

    private void assertInvalidWord(int index, int value) {
        int[] words = {1, 1, 0, 0, 1, 11, 1, 1, 0, -1, -1, 'a'};
        words[index] = value;
        assertInvalid(words);
    }

    private void assertInvalid(int[] words) {
        assertThrows(IllegalArgumentException.class, () -> new SessionFrame(words));
    }
}
