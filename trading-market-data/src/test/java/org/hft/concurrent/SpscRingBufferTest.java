package org.hft.concurrent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class SpscRingBufferTest {
    @ParameterizedTest
    @ValueSource(ints = {0, -1, 3, 1023, 1 << 30, Integer.MAX_VALUE})
    void rejectsInvalidCapacity(int capacity) {
        assertThrows(IllegalArgumentException.class, () -> new SpscRingBuffer(capacity));
    }

    @Test
    void defaultUsesAll1024CellsAndFullOfferDoesNotOverwrite() {
        SpscRingBuffer buffer = new SpscRingBuffer();
        SpscRingBuffer.Message target = new SpscRingBuffer.Message();
        assertEquals(1024, buffer.capacity());
        assertFalse(buffer.poll(target));
        for (long sequence = 1; sequence <= 1024; sequence++) assertTrue(buffer.offer(sequence * 10, sequence * 10 + 1));
        assertFalse(buffer.offer(-1, -2));
        for (long sequence = 1; sequence <= 1024; sequence++) {
            assertTrue(buffer.poll(target));
            assertEquals(sequence * 10, target.bid());
            assertEquals(sequence * 10 + 1, target.ask());
        }
        assertFalse(buffer.poll(target));
        assertEquals(10240, target.bid()); // Failed poll preserves the last copied message.
        assertEquals(10241, target.ask());
    }

    @Test
    void nullTargetDoesNotRemoveMessage() {
        SpscRingBuffer buffer = new SpscRingBuffer(1);
        assertThrows(NullPointerException.class, () -> buffer.poll(null));
        assertTrue(buffer.offer(Long.MIN_VALUE, Long.MAX_VALUE));
        assertThrows(NullPointerException.class, () -> buffer.poll(null));
        SpscRingBuffer.Message target = new SpscRingBuffer.Message();
        assertTrue(buffer.poll(target));
        assertEquals(Long.MIN_VALUE, target.bid());
        assertEquals(Long.MAX_VALUE, target.ask()); // Transport accepts all long payloads.
        assertFalse(buffer.poll(target));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 1024})
    void matchesIndependentFifoThroughBurstsAndRepeatedWrapAround(int capacity) {
        SpscRingBuffer buffer = new SpscRingBuffer(capacity);
        SpscRingBuffer.Message target = new SpscRingBuffer.Message();
        ArrayDeque<Long> model = new ArrayDeque<>();
        Random random = new Random(20261022);
        long next = 1;
        for (int operation = 0; operation < 50_000; operation++) {
            if (random.nextInt(10) < 6) {
                boolean expected = model.size() < capacity;
                assertEquals(expected, buffer.offer(next * 10, next * 10 + 1));
                if (expected) model.addLast(next++);
            } else {
                assertEquals(!model.isEmpty(), buffer.poll(target));
                if (!model.isEmpty()) {
                    long sequence = model.removeFirst();
                    assertEquals(sequence * 10, target.bid());
                    assertEquals(sequence * 10 + 1, target.ask());
                }
            }
        }
        while (!model.isEmpty()) {
            long sequence = model.removeFirst();
            assertTrue(buffer.poll(target));
            assertEquals(sequence * 10, target.bid());
            assertEquals(sequence * 10 + 1, target.ask());
        }
        assertFalse(buffer.poll(target));
    }

    @ParameterizedTest
    @ValueSource(longs = {Long.MAX_VALUE - 1, -2})
    void cursorsCrossSignedOverflowAndUnsignedWrap(long initial) throws Exception {
        SpscRingBuffer buffer = new SpscRingBuffer(4);
        // Seed an empty buffer before publication, without introducing a test-only production API.
        for (String name : new String[]{"producerSequence", "consumerSequence",
                "cachedConsumerSequence", "cachedProducerSequence"}) {
            Field field = SpscRingBuffer.class.getDeclaredField(name);
            field.setAccessible(true);
            field.setLong(buffer, initial);
        }
        SpscRingBuffer.Message target = new SpscRingBuffer.Message();
        for (int batch = 0; batch < 8; batch++) {
            for (long i = 1; i <= 4; i++) assertTrue(buffer.offer(i * 10, i * 10 + 1));
            assertFalse(buffer.offer(0, 0));
            for (long i = 1; i <= 4; i++) {
                assertTrue(buffer.poll(target));
                assertEquals(i * 10, target.bid());
                assertEquals(i * 10 + 1, target.ask());
            }
            assertFalse(buffer.poll(target));
        }
    }

    @ParameterizedTest
    @ValueSource(longs = {0, Long.MAX_VALUE - 1, -2})
    void refreshesCachedBoundariesAfterPartialDrainAndNewPublication(long initial) throws Exception {
        SpscRingBuffer buffer = new SpscRingBuffer(4);
        for (String name : new String[]{"producerSequence", "consumerSequence",
                "cachedConsumerSequence", "cachedProducerSequence"}) {
            Field field = SpscRingBuffer.class.getDeclaredField(name);
            field.setAccessible(true);
            field.setLong(buffer, initial);
        }
        SpscRingBuffer.Message target = new SpscRingBuffer.Message();
        for (long sequence = 1; sequence <= 4; sequence++) assertTrue(buffer.offer(sequence * 10, sequence * 10 + 1));
        assertFalse(buffer.offer(-1, -1));
        for (long sequence = 1; sequence <= 2; sequence++) {
            assertTrue(buffer.poll(target));
            assertEquals(sequence * 10, target.bid());
            assertEquals(sequence * 10 + 1, target.ask());
        }
        // Producer must refresh its old full boundary to discover two newly freed cells.
        assertTrue(buffer.offer(50, 51));
        assertTrue(buffer.offer(60, 61));
        assertFalse(buffer.offer(-1, -1));
        // Consumer first drains the acquired prefix, then refreshes to observe messages 5 and 6.
        for (long sequence = 3; sequence <= 6; sequence++) {
            assertTrue(buffer.poll(target));
            assertEquals(sequence * 10, target.bid());
            assertEquals(sequence * 10 + 1, target.ask());
        }
        assertFalse(buffer.poll(target));
        assertTrue(buffer.offer(70, 71));
        assertTrue(buffer.poll(target));
        assertEquals(70, target.bid());
        assertEquals(71, target.ask());
        assertFalse(buffer.poll(target));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 1024})
    void transfersInOrderWithProducerAndConsumerSkew(int capacity) throws Exception {
        SpscRingBuffer buffer = new SpscRingBuffer(capacity);
        Throwable[] errors = new Throwable[2];
        Thread producer = Thread.ofPlatform().daemon().unstarted(() -> {
            try {
                for (long sequence = 1; sequence <= 200_000; sequence++) {
                    while (!buffer.offer(sequence * 10, sequence * 10 + 1)) {
                        if (Thread.currentThread().isInterrupted()) return;
                        Thread.onSpinWait();
                    }
                    if (sequence % 8192 == 0) for (int i = 0; i < 1000; i++) Thread.onSpinWait();
                }
            } catch (Throwable failure) { errors[0] = failure; }
        });
        Thread consumer = Thread.ofPlatform().daemon().unstarted(() -> {
            try {
                SpscRingBuffer.Message target = new SpscRingBuffer.Message();
                for (long sequence = 1; sequence <= 200_000; sequence++) {
                    while (!buffer.poll(target)) {
                        if (Thread.currentThread().isInterrupted()) return;
                        Thread.onSpinWait();
                    }
                    if (target.bid() != sequence * 10 || target.ask() != target.bid() + 1) {
                        throw new AssertionError("Payload or FIFO violated at " + sequence);
                    }
                    if (sequence % 4096 == 0) for (int i = 0; i < 1000; i++) Thread.onSpinWait();
                }
            } catch (Throwable failure) { errors[1] = failure; }
        });
        producer.start();
        consumer.start();
        try {
            long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
            assertTrue(joinUntil(producer, deadline), "producer timeout");
            assertTrue(joinUntil(consumer, deadline), "consumer timeout");
            assertNull(errors[0]);
            assertNull(errors[1]);
            assertFalse(buffer.poll(new SpscRingBuffer.Message()));
        } finally {
            producer.interrupt();
            consumer.interrupt();
            producer.join(1000);
            consumer.join(1000);
        }
    }

    private static boolean joinUntil(Thread thread, long deadline) throws InterruptedException {
        long remaining = deadline - System.nanoTime();
        return remaining > 0 ? thread.join(Duration.ofNanos(remaining)) : !thread.isAlive();
    }
}
