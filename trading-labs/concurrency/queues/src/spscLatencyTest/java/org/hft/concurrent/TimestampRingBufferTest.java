package org.hft.concurrent;

import org.junit.jupiter.api.Test;
import java.lang.reflect.Field;
import java.time.Duration;
import static org.junit.jupiter.api.Assertions.*;

class TimestampRingBufferTest {
    @Test
    void publishesTimestampWithTheMatchingPayloadBetweenThreads() throws Exception {
        SpscRingBuffer q = new SpscRingBuffer(1024);
        Throwable[] errors = new Throwable[2];
        Thread producer = Thread.ofPlatform().daemon().unstarted(() -> {
            try {
                for (long sequence = 1; sequence <= 200_000; sequence++) {
                    while (!q.offer(sequence * 10, sequence * 10 + 1, -sequence * 123)) {
                        if (Thread.currentThread().isInterrupted()) return;
                        Thread.onSpinWait();
                    }
                }
            } catch (Throwable error) { errors[0] = error; }
        });
        Thread consumer = Thread.ofPlatform().daemon().unstarted(() -> {
            try {
                SpscRingBuffer.Message target = new SpscRingBuffer.Message();
                for (long sequence = 1; sequence <= 200_000; sequence++) {
                    while (!q.poll(target)) {
                        if (Thread.currentThread().isInterrupted()) return;
                        Thread.onSpinWait();
                    }
                    if (target.bid() != sequence * 10 || target.ask() != target.bid() + 1
                            || target.timestampNanos() != -sequence * 123) {
                        throw new AssertionError("Mismatched timestamp/payload at " + sequence);
                    }
                }
            } catch (Throwable error) { errors[1] = error; }
        });
        producer.start();
        consumer.start();
        try {
            assertTrue(producer.join(Duration.ofSeconds(15)));
            assertTrue(consumer.join(Duration.ofSeconds(15)));
            assertNull(errors[0]);
            assertNull(errors[1]);
        } finally {
            producer.interrupt();
            consumer.interrupt();
            producer.join(1000);
            consumer.join(1000);
        }
    }

    @Test
    void timestampSharesPayloadLifetimeAcrossFullEmptyAndReuse() {
        SpscRingBuffer q = new SpscRingBuffer(1);
        SpscRingBuffer.Message target = new SpscRingBuffer.Message();
        for (long timestamp : new long[]{Long.MIN_VALUE, -1, 0, 1, Long.MAX_VALUE}) {
            assertTrue(q.offer(10, 11, timestamp));
            assertFalse(q.offer(20, 21, 999));
            assertTrue(q.poll(target));
            assertEquals(10, target.bid());
            assertEquals(11, target.ask());
            assertEquals(timestamp, target.timestampNanos());
            assertFalse(q.poll(target));
            assertEquals(timestamp, target.timestampNanos());
        }
        assertTrue(q.offer(30, 31));
        assertTrue(q.poll(target));
        assertEquals(0, target.timestampNanos());
    }

    @Test
    void timestampSurvivesCursorOverflowAndRepeatedSlotWrap() throws Exception {
        SpscRingBuffer q = new SpscRingBuffer(4);
        for (String name : new String[]{"producerSequence", "consumerSequence", "cachedConsumerSequence", "cachedProducerSequence"}) {
            Field field = SpscRingBuffer.class.getDeclaredField(name);
            field.setAccessible(true);
            field.setLong(q, Long.MAX_VALUE - 1);
        }
        SpscRingBuffer.Message target = new SpscRingBuffer.Message();
        for (long batch = 0; batch < 100; batch++) {
            for (long i = 1; i <= 4; i++) assertTrue(q.offer(i, i + 1, batch * 4 + i));
            assertFalse(q.offer(0, 0, -1));
            for (long i = 1; i <= 4; i++) {
                assertTrue(q.poll(target));
                assertEquals(i, target.bid());
                assertEquals(i + 1, target.ask());
                assertEquals(batch * 4 + i, target.timestampNanos());
            }
        }
    }
}
