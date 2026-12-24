package com.termux.terminal;

import java.util.Arrays;
import junit.framework.TestCase;

public class OutboundBufferTest extends TestCase {
    private static byte[] readAll(SessionOutputQueue queue) {
        byte[] out = new byte[32];
        int count = queue.read(out, false);
        return Arrays.copyOf(out, count);
    }

    public void testOrderingAndPauseResume() {
        SessionOutputQueue target = new SessionOutputQueue(8);
        OutboundBuffer buffer = new OutboundBuffer(16, 3);
        try {
            assertTrue(buffer.flush(target));
            assertTrue(buffer.offer(new byte[]{1, 2, 3, 4, 5}, 0, 5));
            assertTrue(buffer.flush(target));
            assertTrue(buffer.offer(new byte[]{6, 7, 8}, 0, 3));
            assertTrue(buffer.flush(target));
            byte[] first = new byte[4];
            assertEquals(4, target.read(first, false));
            assertTrue(Arrays.equals(new byte[]{1, 2, 3, 4}, first));

            byte[] staged = {9, 10, 11, 12, 13};
            assertTrue(buffer.offer(staged, 0, staged.length));
            Arrays.fill(staged, (byte) 0);
            assertFalse(buffer.flush(target));
            assertEquals(16, buffer.remainingCapacity());

            byte[] rest = readAll(target);
            assertTrue(Arrays.equals(new byte[]{5, 6, 7, 8, 9, 10, 11}, rest));
            assertTrue(buffer.flush(target));
            byte[] tail = readAll(target);
            assertTrue(Arrays.equals(new byte[]{12, 13}, tail));
            assertEquals(0, target.read(new byte[1], false));
        } finally {
            target.close();
            buffer.close();
        }
    }

    public void testFullTargetPausesAndResumesWithoutReorder() {
        SessionOutputQueue target = new SessionOutputQueue(4);
        OutboundBuffer buffer = new OutboundBuffer(8, 2);
        try {
            assertTrue(buffer.offer(new byte[]{1, 2, 3}, 0, 3));
            assertTrue(buffer.flush(target));
            assertTrue(buffer.offer(new byte[]{4, 5, 6}, 0, 3));
            assertFalse(buffer.flush(target));
            byte[] read = new byte[2];
            assertEquals(2, target.read(read, false));
            assertTrue(Arrays.equals(new byte[]{1, 2}, read));
            assertTrue(buffer.flush(target));
            byte[] rest = readAll(target);
            assertTrue(Arrays.equals(new byte[]{3, 4, 5, 6}, rest));
        } finally {
            target.close();
            buffer.close();
        }
    }

    public void testOfferRejectsWholeSliceWhenFullAndClose() {
        SessionOutputQueue target = new SessionOutputQueue(8);
        OutboundBuffer buffer = new OutboundBuffer(4, 2);
        try {
            assertTrue(buffer.offer(new byte[]{1, 2, 3}, 0, 3));
            assertEquals(1, buffer.remainingCapacity());
            assertFalse(buffer.offer(new byte[]{4, 5}, 0, 2));
            assertEquals(1, buffer.remainingCapacity());
            buffer.close();
            assertFalse(buffer.offer(new byte[]{4}, 0, 1));
            assertTrue(buffer.flush(target));
            assertEquals(0, target.read(new byte[1], false));
        } finally {
            target.close();
        }
    }

    public void testClosedTargetDiscardsStagedBytes() {
        SessionOutputQueue target = new SessionOutputQueue(4);
        OutboundBuffer buffer = new OutboundBuffer(4, 2);
        assertTrue(buffer.offer(new byte[]{1, 2, 3, 4}, 0, 4));
        target.close();
        assertTrue(buffer.flush(target));
        assertTrue(buffer.flush(target));
        assertEquals(-1, target.read(new byte[1], false));
        assertFalse(buffer.offer(new byte[]{5}, 0, 1));
        buffer.close();
        assertFalse(buffer.offer(new byte[]{6}, 0, 1));
    }
}
