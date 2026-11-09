package org.hft.concurrent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.hft.concurrent.MpscRingBuffer.PollResult.*;
import static org.junit.jupiter.api.Assertions.*;

class MpscRingBufferTest {
    @ParameterizedTest
    @ValueSource(ints = {0, -1, 3, 1023, 1 << 30, Integer.MAX_VALUE})
    void rejectsInvalidCapacity(int capacity) {
        assertThrows(IllegalArgumentException.class, () -> new MpscRingBuffer(capacity));
    }

    @Test
    void usesAll1024CellsAndPreservesPayloadOnFailedOperations() {
        MpscRingBuffer buffer = new MpscRingBuffer();
        var target = new MpscRingBuffer.Message();
        assertEquals(1024, buffer.capacity());
        assertEquals(EMPTY, buffer.poll(target));
        for (int i = 0; i < 1024; i++) assertTrue(buffer.offer(i, i + 1));
        assertFalse(buffer.offer(-1, -2));
        for (int i = 0; i < 1024; i++) {
            assertEquals(SUCCESS, buffer.poll(target));
            assertEquals(i, target.bid());
            assertEquals(i + 1, target.ask());
        }
        assertEquals(EMPTY, buffer.poll(target));
        assertEquals(1023, target.bid());
        assertEquals(1024, target.ask());
    }

    @Test
    void nullTargetDoesNotConsumeAndAllLongPayloadsAreAccepted() {
        var buffer = new MpscRingBuffer(1);
        assertThrows(NullPointerException.class, () -> buffer.poll(null));
        assertTrue(buffer.offer(Long.MIN_VALUE, Long.MAX_VALUE));
        assertThrows(NullPointerException.class, () -> buffer.poll(null));
        var target = new MpscRingBuffer.Message();
        assertEquals(SUCCESS, buffer.poll(target));
        assertEquals(Long.MIN_VALUE, target.bid());
        assertEquals(Long.MAX_VALUE, target.ask());
        assertEquals(EMPTY, buffer.poll(target));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 1024})
    void matchesIndependentFifoThroughBurstsAndSlotReuse(int capacity) {
        var buffer = new MpscRingBuffer(capacity);
        var target = new MpscRingBuffer.Message();
        var model = new ArrayDeque<Long>();
        var random = new Random(20261024);
        long next = 0;
        for (int i = 0; i < 100_000; i++) {
            if (random.nextBoolean()) {
                boolean accepted = buffer.offer(next, next + 1);
                assertEquals(model.size() < capacity, accepted);
                if (accepted) model.addLast(next++);
            } else {
                assertEquals(model.isEmpty() ? EMPTY : SUCCESS, buffer.poll(target));
                if (!model.isEmpty()) {
                    assertEquals(model.removeFirst().longValue(), target.bid());
                    assertEquals(target.bid() + 1, target.ask());
                }
            }
        }
        while (!model.isEmpty()) {
            assertEquals(SUCCESS, buffer.poll(target));
            assertEquals(model.removeFirst().longValue(), target.bid());
            assertEquals(target.bid() + 1, target.ask());
        }
        assertEquals(EMPTY, buffer.poll(target));
    }

    @ParameterizedTest
    @ValueSource(longs = {Long.MAX_VALUE - 2, -3})
    void ticketsSurviveSignedOverflowAndZeroCrossing(long initial) throws Exception {
        var buffer = new MpscRingBuffer(4);
        seedEmpty(buffer, initial);
        var target = new MpscRingBuffer.Message();
        for (int batch = 0; batch < 10; batch++) {
            assertEquals(EMPTY, buffer.poll(target));
            for (int i = 0; i < 4; i++) assertTrue(buffer.offer(batch * 4 + i, i));
            assertFalse(buffer.offer(-1, -1));
            for (int i = 0; i < 4; i++) {
                assertEquals(SUCCESS, buffer.poll(target));
                assertEquals(batch * 4 + i, target.bid());
                assertEquals(i, target.ask());
            }
        }
    }

    @ParameterizedTest
    @ValueSource(longs = {0, Long.MAX_VALUE, -1})
    void delayedPublicationCannotBeOvertakenEvenOnSlotReuse(long initial) throws Exception {
        var claimed = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var failures = new AtomicReference<Throwable>();
        var buffer = new MpscRingBuffer(2, ticket -> {
            if (ticket == initial) {
                claimed.countDown();
                try {
                    if (!resume.await(10, TimeUnit.SECONDS)) throw new AssertionError("resume timeout");
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(error);
                }
            }
        });
        seedEmpty(buffer, initial);
        var target = new MpscRingBuffer.Message();
        Thread first = worker(failures, () -> assertTrue(buffer.offer(10, 11)));
        Thread second = worker(failures, () -> assertTrue(buffer.offer(20, 21)));
        first.start();
        try {
            assertTrue(claimed.await(10, TimeUnit.SECONDS));
            assertEquals(PENDING, buffer.poll(target)); // Claimed, not yet written.
            second.start();
            assertTrue(second.join(Duration.ofSeconds(10)));
            assertNull(failures.get());
            assertFalse(buffer.offer(999, 1000)); // Reservations count towards capacity.
            assertEquals(PENDING, buffer.poll(target)); // Ticket 1 is ready, ticket 0 is not.
            assertEquals(0, target.bid());
            assertEquals(0, target.ask());
            resume.countDown();
            assertTrue(first.join(Duration.ofSeconds(10)));
            assertNull(failures.get());
            assertEquals(SUCCESS, buffer.poll(target));
            assertEquals(10, target.bid());
            assertEquals(11, target.ask());
            assertTrue(buffer.offer(30, 31)); // Reuse slot 0 while slot 1 is still occupied.
            assertEquals(SUCCESS, buffer.poll(target));
            assertEquals(20, target.bid());
            assertEquals(21, target.ask());
            assertEquals(SUCCESS, buffer.poll(target));
            assertEquals(30, target.bid());
            assertEquals(31, target.ask());
            assertEquals(EMPTY, buffer.poll(target));
        } finally {
            resume.countDown();
            first.interrupt();
            second.interrupt();
            first.join(1000);
            second.join(1000);
        }
    }

    private static Thread worker(AtomicReference<Throwable> failures, Runnable body) {
        return Thread.ofPlatform().daemon().unstarted(() -> {
            try { body.run(); }
            catch (Throwable error) { failures.compareAndSet(null, error); }
        });
    }

    private static void seedEmpty(MpscRingBuffer buffer, long initial) throws Exception {
        for (String name : new String[]{"producerSequence", "consumerSequence"}) {
            Field field = MpscRingBuffer.class.getDeclaredField(name);
            field.setAccessible(true);
            field.setLong(buffer, initial);
        }
        Field field = MpscRingBuffer.class.getDeclaredField("published");
        field.setAccessible(true);
        long[] published = (long[]) field.get(buffer);
        for (int i = 0; i < buffer.capacity(); i++) {
            long nextTicket = initial + i;
            published[(int) nextTicket & (buffer.capacity() - 1)] = nextTicket - buffer.capacity();
        }
    }
}
