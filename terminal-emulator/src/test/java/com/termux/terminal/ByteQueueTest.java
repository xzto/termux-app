package com.termux.terminal;

import junit.framework.TestCase;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

public class ByteQueueTest extends TestCase {

	private static void assertArrayEquals(byte[] expected, byte[] actual) {
		if (expected.length != actual.length) {
			fail("Difference array length");
		}
		for (int i = 0; i < expected.length; i++) {
			if (expected[i] != actual[i]) {
				fail("Inequals at index=" + i + ", expected=" + (int) expected[i] + ", actual=" + (int) actual[i]);
			}
		}
	}

	public void testCompleteWrites() throws Exception {
		ByteQueue q = new ByteQueue(10);
		assertTrue(q.write(new byte[]{1, 2, 3}, 0, 3));

		byte[] arr = new byte[10];
		assertEquals(3, q.read(arr, true));
		assertArrayEquals(new byte[]{1, 2, 3}, new byte[]{arr[0], arr[1], arr[2]});

		assertTrue(q.write(new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10}, 0, 10));
		assertEquals(10, q.read(arr, true));
		assertArrayEquals(new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10}, arr);
	}

	public void testQueueWraparound() throws Exception {
		ByteQueue q = new ByteQueue(10);

		byte[] origArray = new byte[]{1, 2, 3, 4, 5, 6};
		byte[] readArray = new byte[origArray.length];
		for (int i = 0; i < 20; i++) {
			q.write(origArray, 0, origArray.length);
			assertEquals(origArray.length, q.read(readArray, true));
			assertArrayEquals(origArray, readArray);
		}
	}

	public void testWriteNotesClosing() throws Exception {
		ByteQueue q = new ByteQueue(10);
		q.close();
		assertFalse(q.write(new byte[]{1, 2, 3}, 0, 3));
	}

	public void testReadNonBlocking() throws Exception {
		ByteQueue q = new ByteQueue(10);
		assertEquals(0, q.read(new byte[128], false));
	}

	private static Thread startDaemon(FutureTask<?> task) {
		Thread thread = new Thread(task);
		thread.setDaemon(true);
		thread.start();
		return thread;
	}

	public void testBlockingWriteLargerThanCapacity() throws Exception {
		ByteQueue q = new ByteQueue(4096);
		byte[] data = new byte[64 * 1024 + 1];
		for (int i = 0; i < data.length; i++) data[i] = (byte) (i ^ (i >>> 8));
		FutureTask<Boolean> write = new FutureTask<>(() -> q.write(data, 0, data.length));
		FutureTask<byte[]> read = new FutureTask<>(() -> {
			byte[] actual = new byte[data.length];
			byte[] part = new byte[1531];
			int offset = 0;
			while (offset < actual.length) {
				int count = q.read(part, true);
				assertTrue("unexpected empty read or close", count > 0);
				System.arraycopy(part, 0, actual, offset, count);
				offset += count;
			}
			return actual;
		});
		Thread writer = startDaemon(write);
		Thread reader = startDaemon(read);
		try {
			assertTrue(write.get(2, TimeUnit.SECONDS));
			assertArrayEquals(data, read.get(2, TimeUnit.SECONDS));
			assertEquals(0, q.read(new byte[1], false));
		} finally {
			q.close();
			writer.join(2000);
			reader.join(2000);
		}
	}

	public void testCloseWakesBlockedWriter() throws Exception {
		ByteQueue q = new ByteQueue(1);
		CountDownLatch started = new CountDownLatch(1);
		FutureTask<Boolean> write = new FutureTask<>(() -> {
			synchronized (q) {
				// close() cannot acquire the monitor until write() waits for space.
				started.countDown();
				return q.write(new byte[]{1, 2}, 0, 2);
			}
		});
		Thread writer = startDaemon(write);
		try {
			assertTrue(started.await(2, TimeUnit.SECONDS));
			q.close();
			assertFalse(write.get(2, TimeUnit.SECONDS));
		} finally {
			q.close();
			writer.join(2000);
		}
	}

	public void testInvalidBlockingSliceDoesNotAppendPrefix() {
		ByteQueue q = new ByteQueue(2);
		byte[] bytes = {1, 2};
		assertTrue(q.write(bytes, 0, 1));
		assertEquals(1, q.read(new byte[1], false));
		try {
			q.write(bytes, 1, Integer.MAX_VALUE);
			fail("overflowing slice accepted");
		} catch (IllegalArgumentException expected) {
			assertEquals(0, q.read(bytes, false));
		}
	}

	public void testTryWriteInsufficientRoomDoesNotWritePartially() throws Exception {
		ByteQueue q = new ByteQueue(4);
		FutureTask<Void> offers = new FutureTask<>(() -> {
			assertFalse(q.tryWrite(new byte[]{1, 2, 3, 4, 5}));
			assertTrue(q.write(new byte[]{1, 2}, 0, 2));
			assertFalse(q.tryWrite(new byte[]{3, 4, 5}));
			assertFalse(q.tryWrite(new byte[]{3, 4, 5, 6, 7}));
			return null;
		});
		Thread producer = startDaemon(offers);
		try {
			offers.get(2, TimeUnit.SECONDS);
			byte[] actual = new byte[4];
			assertEquals(2, q.read(actual, false));
			assertArrayEquals(new byte[]{1, 2, 0, 0}, actual);
			assertEquals(0, q.read(actual, false));
		} finally {
			q.close();
			producer.join(2000);
		}
	}

	public void testTryWriteExactFitWraparoundPreservesFifo() {
		ByteQueue q = new ByteQueue(5);
		assertTrue(q.write(new byte[]{1, 2, 3, 4}, 0, 4));
		byte[] consumed = new byte[3];
		assertEquals(3, q.read(consumed, false));
		assertArrayEquals(new byte[]{1, 2, 3}, consumed);
		assertTrue(q.tryWrite(new byte[]{5, 6, 7, 8}));
		byte[] actual = new byte[5];
		assertEquals(5, q.read(actual, false));
		assertArrayEquals(new byte[]{4, 5, 6, 7, 8}, actual);
	}

	public void testTryWriteEmptyAndClosed() {
		ByteQueue q = new ByteQueue(1);
		assertTrue(q.tryWrite(new byte[0]));
		assertTrue(q.tryWrite(new byte[]{1}));
		assertTrue(q.tryWrite(new byte[0]));
		q.close();
		assertFalse(q.tryWrite(new byte[0]));
		assertFalse(q.tryWrite(new byte[]{2}));
	}

}
