package org.hft.marketdata.agrona;

import org.agrona.MutableDirectBuffer;
import org.agrona.concurrent.MessageHandler;
import org.agrona.concurrent.ringbuffer.RingBuffer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
class AgronaQuoteChannelTest {
    private static final class Capture implements MessageHandler {
        final long[] bids = new long[4];
        int count;

        @Override public void onMessage(int type, MutableDirectBuffer buffer, int offset, int length) {
            assertEquals(1, type);
            assertEquals(16, length);
            long bid = buffer.getLong(offset, AgronaQuoteChannel.BYTE_ORDER);
            assertEquals(bid + 1, buffer.getLong(offset + Long.BYTES, AgronaQuoteChannel.BYTE_ORDER));
            bids[count++] = bid;
        }
    }

    @Test @DisplayName("A-001: one message, type/length/offset and poll limit")
    void oneMessage() {
        Capture capture = new Capture();
        var channel = new AgronaQuoteChannel(capture);
        assertEquals(0, channel.poll(1));
        assertTrue(channel.offer(123, 124));
        assertEquals(1, channel.poll(1));
        assertEquals(123, capture.bids[0]);
        assertEquals(0, channel.poll(1));
        assertThrows(IllegalArgumentException.class, () -> channel.poll(0));
    }

    @Test @DisplayName("A-002/A-003: 4P x 100000, no loss/duplicates, strict per-producer order")
    void concurrentDeliveryAndProducerOrder() throws Exception {
        var result = AgronaExperiment.run(0, 100_000, null);
        assertEquals(400_000, result.consumed());
        assertArrayEquals(new long[]{100_000, 100_000, 100_000, 100_000}, result.perProducer());
    }

    @Test @DisplayName("A-004: claim fails at capacity, resumes after draining")
    void insufficientCapacity() {
        var audit = new AgronaExperiment.Audit();
        var channel = new AgronaQuoteChannel(audit);
        int accepted = 0;
        while (accepted < 2048 && channel.offer(accepted, accepted + 1)) accepted++;
        // 8-byte header + 16-byte payload, aligned to 8 = 24; 8 bytes remain at end.
        assertEquals(1365, accepted);
        assertEquals(RingBuffer.INSUFFICIENT_CAPACITY, channel.tryClaim());
        assertFalse(channel.offer(accepted, accepted + 1));
        pollUntil(channel, audit, accepted);
        assertTrue(channel.offer(accepted, accepted + 1));
        // A read may consume only end padding and return zero before reading the wrapped record.
        pollUntil(channel, audit, accepted + 1L);
        assertEquals(accepted + 1L, audit.count);
    }

    @ParameterizedTest(name = "claim hole: abort A = {0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("A-005/A-006: B committed behind A, read=0, then commit/abort A")
    void delayedCompletion(boolean abortFirst) throws Exception {
        Capture capture = new Capture();
        var channel = new AgronaQuoteChannel(capture);
        var claimedA = new CountDownLatch(1);
        var committedB = new CountDownLatch(1);
        var completeA = new CountDownLatch(1);
        var failure = new AtomicReference<Throwable>();
        Thread p1 = new Thread(() -> {
            int index = RingBuffer.INSUFFICIENT_CAPACITY;
            boolean completed = false;
            try {
                index = channel.tryClaim();
                if (index < 0) throw new IllegalStateException("A claim failed");
                channel.writeClaim(index, 10, 11);
                claimedA.countDown();
                if (!completeA.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("A completion timeout");
                if (abortFirst) channel.abort(index); else channel.commit(index);
                completed = true;
            } catch (Throwable ex) { failure.compareAndSet(null, ex); }
            finally {
                if (index >= 0 && !completed) {
                    try { channel.abort(index); }
                    catch (Throwable ex) { failure.compareAndSet(null, ex); }
                }
            }
        }, "claim-A");
        Thread p2 = new Thread(() -> {
            try {
                if (!channel.offer(20, 21)) throw new IllegalStateException("B claim failed");
                committedB.countDown();
            } catch (Throwable ex) { failure.compareAndSet(null, ex); }
        }, "claim-B");

        try {
            p1.start();
            assertTrue(claimedA.await(10, TimeUnit.SECONDS));
            p2.start();
            assertTrue(committedB.await(10, TimeUnit.SECONDS));
            assertNull(failure.get());
            assertEquals(0, channel.poll(10));
            assertEquals(0, capture.count);
            completeA.countDown();
            p1.join(10_000);
            p2.join(10_000);
            assertFalse(p1.isAlive());
            assertFalse(p2.isAlive());
            assertNull(failure.get());
            assertEquals(abortFirst ? 1 : 2, channel.poll(10));
            if (abortFirst) {
                assertEquals(1, capture.count);
                assertEquals(20, capture.bids[0]);
            } else {
                assertEquals(10, capture.bids[0]);
                assertEquals(20, capture.bids[1]);
            }
            assertEquals(0, channel.poll(10));
        } finally {
            completeA.countDown();
            p1.interrupt();
            p2.interrupt();
            p1.join(5000);
            p2.join(5000);
            assertFalse(p1.isAlive());
            assertFalse(p2.isAlive());
        }
    }

    @Test @DisplayName("A-007: 10000 quotes, end padding and repeated reuse preserve payload")
    void wrapAround() {
        var audit = new AgronaExperiment.Audit();
        var channel = new AgronaQuoteChannel(audit);
        long previous = 0;
        int wraps = 0;
        for (int i = 0; i < 10_000; i++) {
            assertTrue(channel.offer(i, i + 1));
            pollUntil(channel, audit, i + 1L);
            long position = channel.producerPosition();
            if (position / AgronaQuoteChannel.DATA_CAPACITY > previous / AgronaQuoteChannel.DATA_CAPACITY) wraps++;
            previous = position;
        }
        assertTrue(wraps >= 7);
        assertEquals(10_000, audit.count);
        assertEquals(10_000, audit.next[0]);
        assertEquals(channel.producerPosition(), channel.consumerPosition());
        assertTrue(channel.producerPosition() > 10_000L * 24); // Padding consumed bytes too.
    }

    private static void pollUntil(AgronaQuoteChannel channel, AgronaExperiment.Audit audit, long target) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (audit.count < target) {
            assertTrue(System.nanoTime() < deadline, "poll timeout");
            channel.poll(256);
        }
    }
}
