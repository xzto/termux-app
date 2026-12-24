package com.termux.terminal;

import java.util.Arrays;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import junit.framework.TestCase;

public class SessionOutputQueueTest extends TestCase {
    public void testMixedSlicesCopiedInFifoOrderAcrossWraparound() {
        SessionOutputQueue queue = new SessionOutputQueue(6);
        byte[] input = {9, 1, 2, 3, 9};
        assertEquals(ByteQueue.OfferResult.ACCEPTED, queue.offer(input, 1, 3));
        Arrays.fill(input, (byte) 0);
        byte[] first = new byte[2];
        assertEquals(2, queue.read(first, false));
        assertTrue(Arrays.equals(new byte[]{1, 2}, first));
        byte[] reply = {9, 4, 5, 6, 7, 9};
        assertEquals(ByteQueue.OfferResult.ACCEPTED, queue.offer(reply, 1, 4));
        Arrays.fill(reply, (byte) 0);
        assertEquals(ByteQueue.OfferResult.ACCEPTED, queue.offer(new byte[]{8}, 0, 1));
        byte[] rest = new byte[6];
        assertEquals(6, queue.read(rest, false));
        assertTrue(Arrays.equals(new byte[]{3, 4, 5, 6, 7, 8}, rest));
    }

    private static Thread startDaemon(FutureTask<?> task) {
        Thread thread = new Thread(task);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    public void testCompetingOffersOnlyAppendOneCompleteSliceWhenSpaceIsLimited() throws Exception {
        SessionOutputQueue queue = new SessionOutputQueue(4);
        CyclicBarrier start = new CyclicBarrier(2);
        byte[] input = {1, 2, 3};
        byte[] reply = {4, 5, 6};
        FutureTask<ByteQueue.OfferResult> userOffer = new FutureTask<>(() -> {
            start.await(2, TimeUnit.SECONDS);
            return queue.offer(input, 0, input.length);
        });
        FutureTask<ByteQueue.OfferResult> replyOffer = new FutureTask<>(() -> {
            start.await(2, TimeUnit.SECONDS);
            return queue.offer(reply, 0, reply.length);
        });
        Thread user = startDaemon(userOffer);
        Thread responder = startDaemon(replyOffer);
        try {
            ByteQueue.OfferResult userResult = userOffer.get(2, TimeUnit.SECONDS);
            ByteQueue.OfferResult replyResult = replyOffer.get(2, TimeUnit.SECONDS);
            boolean userFirst = userResult == ByteQueue.OfferResult.ACCEPTED;
            assertEquals(ByteQueue.OfferResult.ACCEPTED, userFirst ? userResult : replyResult);
            assertEquals(ByteQueue.OfferResult.FULL, userFirst ? replyResult : userResult);
            byte[] actual = new byte[3];
            assertEquals(3, queue.read(actual, false));
            assertTrue(Arrays.equals(userFirst ? input : reply, actual));
            assertEquals(0, queue.read(actual, false));
        } finally {
            queue.close();
            user.join(2000);
            responder.join(2000);
        }
    }

    public void testStalledConsumerReturnsFullWithoutPartialWrite() throws Exception {
        SessionOutputQueue queue = new SessionOutputQueue(3);
        FutureTask<Void> offers = new FutureTask<>(() -> {
            assertEquals(ByteQueue.OfferResult.FULL, queue.offer(new byte[4], 0, 4));
            assertEquals(ByteQueue.OfferResult.ACCEPTED, queue.offer(new byte[]{1, 2}, 0, 2));
            assertEquals(ByteQueue.OfferResult.FULL, queue.offer(new byte[]{3, 4}, 0, 2));
            assertEquals(ByteQueue.OfferResult.ACCEPTED, queue.offer(new byte[]{5}, 0, 1));
            assertEquals(ByteQueue.OfferResult.FULL, queue.offer(new byte[]{6}, 0, 1));
            return null;
        });
        Thread producer = startDaemon(offers);
        try {
            offers.get(2, TimeUnit.SECONDS);
            byte[] actual = new byte[3];
            assertEquals(3, queue.read(actual, false));
            assertTrue(Arrays.equals(new byte[]{1, 2, 5}, actual));
            assertEquals(0, queue.read(actual, false));
        } finally {
            queue.close();
            producer.join(2000);
        }
    }

    public void testOfferWakesBlockedReader() throws Exception {
        assertReaderWakes(false);
    }

    public void testCloseWakesBlockedReader() throws Exception {
        assertReaderWakes(true);
    }

    private static void assertReaderWakes(boolean close) throws Exception {
        SessionOutputQueue queue = new SessionOutputQueue(2);
        byte[] bytes = new byte[2];
        FutureTask<Integer> read = new FutureTask<>(() -> queue.read(bytes, true));
        Thread reader = startDaemon(read);
        try {
            long start = System.nanoTime();
            while (reader.getState() != Thread.State.WAITING && reader.isAlive()
                    && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(2)) {
                Thread.sleep(1);
            }
            assertEquals("reader did not block", Thread.State.WAITING, reader.getState());
            if (close) {
                queue.close();
                assertEquals(-1, read.get(2, TimeUnit.SECONDS).intValue());
            } else {
                assertEquals(ByteQueue.OfferResult.ACCEPTED, queue.offer(new byte[]{1, 2}, 0, 2));
                assertEquals(2, read.get(2, TimeUnit.SECONDS).intValue());
                assertTrue(Arrays.equals(new byte[]{1, 2}, bytes));
            }
        } finally {
            queue.close();
            reader.join(2000);
        }
    }

    public void testCloseDiscardsPendingBytesAndRejectsOffers() {
        SessionOutputQueue queue = new SessionOutputQueue(1);
        assertEquals(ByteQueue.OfferResult.ACCEPTED, queue.offer(new byte[]{1}, 0, 1));
        queue.close();
        queue.close();
        assertEquals(-1, queue.read(new byte[1], false));
        assertEquals(ByteQueue.OfferResult.CLOSED, queue.offer(new byte[0], 0, 0));
        assertEquals(ByteQueue.OfferResult.CLOSED, queue.offer(new byte[]{2}, 0, 1));
    }

    public void testSliceValidationAndEmptyOffers() {
        SessionOutputQueue queue = new SessionOutputQueue(1);
        byte[] bytes = {1};
        assertEquals(ByteQueue.OfferResult.ACCEPTED, queue.offer(bytes, 1, 0));
        assertEquals(ByteQueue.OfferResult.ACCEPTED, queue.offer(bytes, 0, 1));
        assertEquals(ByteQueue.OfferResult.ACCEPTED, queue.offer(bytes, 0, 0));
        assertInvalidSlice(queue, bytes, -1, 1);
        assertInvalidSlice(queue, bytes, 0, -1);
        assertInvalidSlice(queue, bytes, 2, 0);
        assertInvalidSlice(queue, bytes, 1, 1);
        assertInvalidSlice(queue, bytes, Integer.MAX_VALUE, Integer.MAX_VALUE);
        queue.close();
        assertInvalidSlice(queue, bytes, -1, 0);
        try {
            queue.offer(null, 0, 0);
            fail("null slice accepted");
        } catch (NullPointerException expected) {
            // Expected even after close.
        }
    }

    private static void assertInvalidSlice(SessionOutputQueue queue, byte[] bytes, int offset, int count) {
        try {
            queue.offer(bytes, offset, count);
            fail("invalid slice accepted");
        } catch (IndexOutOfBoundsException expected) {
            // Expected.
        }
    }
}
