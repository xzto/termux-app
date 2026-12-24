package com.termux.view;

import junit.framework.TestCase;

public class TerminalViewGraphicsAnimationTest extends TestCase {

    public void testNoAnimationSchedulesNothing() {
        assertEquals(-1L, TerminalView.graphicsAnimationDelayMs(-1L, 100L, -1L));
    }

    public void testFutureDeadlineSchedulesRemainingDelay() {
        assertEquals(25L, TerminalView.graphicsAnimationDelayMs(125L, 100L, -1L));
        // A callback that fired slightly early before its deadline is still rescheduled.
        assertEquals(10L, TerminalView.graphicsAnimationDelayMs(125L, 115L, 125L));
    }

    public void testPastDueDeadlineSchedulesImmediateRedraw() {
        assertEquals(0L, TerminalView.graphicsAnimationDelayMs(90L, 100L, -1L));
    }

    public void testStaleRetainedDeadlineDoesNotReschedule() {
        assertEquals(-1L, TerminalView.graphicsAnimationDelayMs(100L, 100L, 100L));
        assertEquals(-1L, TerminalView.graphicsAnimationDelayMs(90L, 100L, 90L));
    }
}
