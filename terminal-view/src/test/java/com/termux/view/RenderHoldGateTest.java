package com.termux.view;

import junit.framework.TestCase;

public class RenderHoldGateTest extends TestCase {

    public void testHoldCoalescesRedrawsUntilRelease() {
        RenderHoldGate gate = new RenderHoldGate();
        assertFalse(gate.isDeferring());
        assertFalse(gate.deferRedraw(1000L));

        assertFalse(gate.setHeld(true, 1000L));
        assertTrue(gate.isDeferring());
        assertTrue(gate.deferRedraw(1000L));
        assertTrue(gate.hasPendingRedraw());
        assertTrue(gate.deferRedraw(1100L));
        assertTrue(gate.shouldSkipDraw(1100L));
        assertEquals(RenderHoldGate.MAX_HOLD_MS - 100L, gate.timeoutDelayMs(1100L));

        assertTrue(gate.setHeld(false, 1200L));
        assertFalse(gate.isDeferring());
        assertEquals(-1L, gate.timeoutDelayMs(1200L));
        assertFalse(gate.deferRedraw(1200L));
        assertFalse(gate.shouldSkipDraw(1200L));
        gate.onDrawStarted();
        assertFalse(gate.hasPendingRedraw());
    }

    public void testReleaseRequestsFinalFrameEvenWithoutPendingRedraw() {
        RenderHoldGate gate = new RenderHoldGate();
        gate.setHeld(true, 1000L);
        assertTrue(gate.setHeld(false, 1010L));
        assertFalse(gate.setHeld(false, 1020L));
    }

    public void testTimeoutWakesCurrentHoldAndNextHoldRearms() {
        RenderHoldGate gate = new RenderHoldGate();
        gate.setHeld(true, 0L);
        assertTrue(gate.deferRedraw(0L));
        assertFalse(gate.expire(RenderHoldGate.MAX_HOLD_MS - 1L));
        assertTrue(gate.isDeferring());

        assertTrue(gate.expire(RenderHoldGate.MAX_HOLD_MS));
        assertTrue(gate.isForcedAwake());
        assertFalse(gate.isDeferring());
        assertFalse(gate.deferRedraw(RenderHoldGate.MAX_HOLD_MS));
        assertEquals(-1L, gate.timeoutDelayMs(RenderHoldGate.MAX_HOLD_MS));
        gate.onDrawStarted();

        // A duplicate hold start must not re-freeze until the backend actually releases.
        assertFalse(gate.setHeld(true, RenderHoldGate.MAX_HOLD_MS + 1L));
        assertFalse(gate.isDeferring());

        assertTrue(gate.setHeld(false, RenderHoldGate.MAX_HOLD_MS + 2L));
        assertFalse(gate.setHeld(true, RenderHoldGate.MAX_HOLD_MS + 3L));
        assertTrue(gate.isDeferring());
        assertEquals(RenderHoldGate.MAX_HOLD_MS,
            gate.timeoutDelayMs(RenderHoldGate.MAX_HOLD_MS + 3L));
    }

    public void testExpiredDeadlineWakesOnNextRedrawRequest() {
        RenderHoldGate gate = new RenderHoldGate();
        gate.setHeld(true, 10L);
        assertFalse(gate.deferRedraw(10L + RenderHoldGate.MAX_HOLD_MS));
        assertTrue(gate.isForcedAwake());
        assertFalse(gate.isDeferring());
    }

    public void testBackgroundWakeDoesNotRearmUntilRelease() {
        RenderHoldGate gate = new RenderHoldGate();
        gate.setHeld(true, 1000L);
        assertTrue(gate.deferRedraw(1000L));
        assertTrue(gate.wake());
        assertFalse(gate.isDeferring());
        assertFalse(gate.wake());
        assertFalse(gate.deferRedraw(1010L));
        gate.onDrawStarted();

        assertFalse(gate.setHeld(true, 1020L));
        assertFalse(gate.isDeferring());
        assertTrue(gate.setHeld(false, 1030L));
        assertFalse(gate.setHeld(true, 1040L));
        assertTrue(gate.isDeferring());
    }

    public void testResetClearsHoldAndPendingRedraw() {
        RenderHoldGate gate = new RenderHoldGate();
        gate.setHeld(true, 1000L);
        assertTrue(gate.deferRedraw(1000L));
        gate.reset();
        assertFalse(gate.isRenderHeld());
        assertFalse(gate.isForcedAwake());
        assertFalse(gate.isDeferring());
        assertFalse(gate.hasPendingRedraw());
        assertEquals(-1L, gate.timeoutDelayMs(1000L));
    }
}
