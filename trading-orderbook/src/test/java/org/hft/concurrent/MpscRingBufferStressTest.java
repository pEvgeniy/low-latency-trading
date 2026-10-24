package org.hft.concurrent;

import com.sun.management.ThreadMXBean;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.hft.concurrent.MpscRingBuffer.PollResult.*;
import static org.junit.jupiter.api.Assertions.*;

class MpscRingBufferStressTest {
    private static final int PRODUCERS = 4;

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 1024})
    void transfersWithoutLossDuplicatesOrProducerReordering(int capacity) throws Exception {
        int perProducer = capacity == 1024 ? 2_500_000 : 25_000;
        int warmupCount = 200_000;
        var warmup = new MpscRingBuffer(capacity);
        var buffer = new MpscRingBuffer(capacity);
        var target = new MpscRingBuffer.Message();
        // Consumer verification storage and all workers are prepared outside the measured region.
        boolean[] warmupSeen = new boolean[PRODUCERS * warmupCount];
        boolean[] seen = new boolean[PRODUCERS * perProducer];
        int[] warmupNext = new int[PRODUCERS];
        int[] next = new int[PRODUCERS];
        var start = new CountDownLatch(1);
        var warmed = new CountDownLatch(PRODUCERS + 1);
        var failure = new AtomicReference<Throwable>();
        long[] allocated = new long[PRODUCERS + 1];
        ThreadMXBean allocations = allocationCounter();
        Thread[] workers = new Thread[PRODUCERS + 1];
        for (int producer = 0; producer < PRODUCERS; producer++) {
            int id = producer;
            workers[id] = worker(failure, () -> {
                await(start);
                produce(warmup, id, warmupCount, failure);
                allocatedBytes(allocations); // Initialize measurement code before the barrier.
                warmed.countDown();
                await(warmed);
                long before = allocatedBytes(allocations);
                produce(buffer, id, perProducer, failure);
                allocated[id] = allocatedBytes(allocations) - before;
            });
        }
        workers[PRODUCERS] = worker(failure, () -> {
            await(start);
            consume(warmup, target, warmupCount, warmupSeen, warmupNext, failure);
            allocatedBytes(allocations);
            warmed.countDown();
            await(warmed);
            long before = allocatedBytes(allocations);
            consume(buffer, target, perProducer, seen, next, failure);
            allocated[PRODUCERS] = allocatedBytes(allocations) - before;
        });
        for (Thread thread : workers) thread.start();
        start.countDown();
        try {
            long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
            for (Thread thread : workers) {
                long remaining = deadline - System.nanoTime();
                assertTrue(!thread.isAlive() || remaining > 0 && thread.join(Duration.ofNanos(remaining)),
                        "worker timeout");
            }
            if (failure.get() != null) throw new AssertionError("worker failure", failure.get());
            for (int sequence : next) assertEquals(perProducer, sequence);
            for (boolean present : seen) if (!present) fail("missing message");
            assertEquals(EMPTY, buffer.poll(target));
            if (allocations != null) {
                System.out.println("MPSC capacity=" + capacity + ", messages=" + seen.length
                        + ", allocated bytes [P0,P1,P2,P3,C]=" + Arrays.toString(allocated));
                for (long bytes : allocated) assertEquals(0L, bytes, "hot-path allocated bytes");
            } else {
                System.out.println("MPSC allocation counter unavailable; correctness verified, capacity=" + capacity);
            }
        } finally {
            for (Thread thread : workers) thread.interrupt();
            for (Thread thread : workers) thread.join(1000);
        }
    }

    private static void produce(MpscRingBuffer buffer, int producer, int count,
                                AtomicReference<Throwable> failure) {
        for (int sequence = 0; sequence < count; sequence++) {
            checkRunning(failure);
            long bid = (long) producer * count + sequence;
            while (!buffer.offer(bid, bid + 1)) {
                checkRunning(failure);
                Thread.onSpinWait();
            }
            // Uneven production rate, without introducing any cross-producer message ordering.
            if ((sequence & 8191) == 0) for (int i = 0; i < producer * 32; i++) Thread.onSpinWait();
        }
    }

    private static void consume(MpscRingBuffer buffer, MpscRingBuffer.Message target, int count,
                                boolean[] seen, int[] next, AtomicReference<Throwable> failure) {
        for (int received = 0; received < seen.length; received++) {
            while (buffer.poll(target) != SUCCESS) {
                checkRunning(failure);
                Thread.onSpinWait();
            }
            long bid = target.bid();
            if (bid < 0 || bid >= seen.length || target.ask() != bid + 1) {
                throw new AssertionError("invalid payload: " + bid + "/" + target.ask());
            }
            int index = (int) bid;
            if (seen[index]) throw new AssertionError("duplicate: " + bid);
            seen[index] = true;
            int producer = index / count;
            int sequence = index % count;
            if (sequence != next[producer]++) throw new AssertionError("producer reordered: " + bid);
            if ((received & 4095) == 0) for (int i = 0; i < 64; i++) Thread.onSpinWait();
        }
    }

    private static void checkRunning(AtomicReference<Throwable> failure) {
        if (Thread.currentThread().isInterrupted() || failure.get() != null) {
            throw new AssertionError("worker cancelled", failure.get());
        }
    }

    private static Thread worker(AtomicReference<Throwable> failure, Runnable body) {
        return Thread.ofPlatform().daemon().unstarted(() -> {
            try { body.run(); }
            catch (Throwable error) { failure.compareAndSet(null, error); }
        });
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(60, TimeUnit.SECONDS)) throw new AssertionError("gate timeout");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new AssertionError(error);
        }
    }

    private static ThreadMXBean allocationCounter() {
        if (!(ManagementFactory.getThreadMXBean() instanceof ThreadMXBean bean)
                || !bean.isThreadAllocatedMemorySupported()) return null;
        if (!bean.isThreadAllocatedMemoryEnabled()) bean.setThreadAllocatedMemoryEnabled(true);
        return bean;
    }

    private static long allocatedBytes(ThreadMXBean bean) {
        return bean == null ? 0 : bean.getCurrentThreadAllocatedBytes();
    }
}
