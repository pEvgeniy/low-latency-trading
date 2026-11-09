package org.hft.experiments.backpressure;

import org.hft.concurrent.MpscRingBuffer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.hft.concurrent.MpscRingBuffer.PollResult.*;
import static org.hft.experiments.backpressure.BackpressureExperiment.*;
import static org.junit.jupiter.api.Assertions.*;

class BackpressureTest {
    @Test
    void rejectFills1024AndRejectsTheOther1024WithoutConsumer() throws Exception {
        var queue = new MpscRingBuffer(1024);
        var failure = new AtomicReference<Throwable>();
        var sender = new BackpressureSender(BackpressurePolicy.REJECT, failure);
        int accepted = 0, rejected = 0;
        for (int id = 0; id < 2048; id++) {
            boolean result = sender.offer(queue, id, id + 1);
            assertEquals(id < 1024, result);
            if (result) accepted++;
            else rejected++;
        }
        assertEquals(1024, accepted);
        assertEquals(1024, rejected);
        assertEquals(1024, sender.fullAttempts());
        assertEquals(1024, QueueOccupancy.sample(queue));
        var consumedFailure = new AtomicReference<Throwable>();
        Thread consumer = Thread.ofPlatform().daemon().unstarted(() -> {
            try {
                var target = new MpscRingBuffer.Message();
                for (int id = 0; id < 1024; id++) {
                    assertEquals(SUCCESS, queue.poll(target));
                    assertEquals(id, target.bid());
                    assertEquals(id + 1, target.ask());
                }
                assertEquals(EMPTY, queue.poll(target)); // None of the rejected IDs leaked in.
                assertEquals(0, QueueOccupancy.sample(queue));
            } catch (Throwable error) { consumedFailure.set(error); }
        });
        consumer.start();
        assertTrue(consumer.join(Duration.ofSeconds(5)));
        assertNull(consumedFailure.get());
    }

    @ParameterizedTest
    @EnumSource(value = BackpressurePolicy.class, names = {"SPIN", "YIELD", "PARK"})
    void retriesDeliverAll2048AfterConsumerIsStarted(BackpressurePolicy policy) throws Exception {
        var queue = new MpscRingBuffer(1024);
        var failure = new AtomicReference<Throwable>();
        var encounteredFull = new CountDownLatch(1);
        var sender = new BackpressureSender(policy, failure, encounteredFull::countDown);
        Thread producer = Thread.ofPlatform().daemon().unstarted(() -> {
            try {
                for (int id = 0; id < 2048; id++) assertTrue(sender.offer(queue, id, id + 1));
            } catch (Throwable error) { failure.compareAndSet(null, error); }
        });
        Thread consumer = Thread.ofPlatform().daemon().unstarted(() -> {
            try {
                var target = new MpscRingBuffer.Message();
                for (int id = 0; id < 2048;) {
                    BackpressureSender.checkRunning(failure);
                    if (queue.poll(target) != SUCCESS) { Thread.onSpinWait(); continue; }
                    assertEquals(id, target.bid());
                    assertEquals(id + 1, target.ask());
                    id++;
                }
                assertEquals(EMPTY, queue.poll(target));
            } catch (Throwable error) { failure.compareAndSet(null, error); }
        });
        producer.start();
        try {
            assertTrue(encounteredFull.await(5, TimeUnit.SECONDS));
            consumer.start();
            assertTrue(producer.join(Duration.ofSeconds(5)));
            assertTrue(consumer.join(Duration.ofSeconds(5)));
            assertNull(failure.get());
            assertTrue(sender.fullAttempts() >= 1);
        } finally {
            failure.compareAndSet(null, new CancellationException());
            producer.interrupt(); consumer.interrupt();
            producer.join(1000); consumer.join(1000);
        }
    }

    @ParameterizedTest
    @EnumSource(value = BackpressurePolicy.class, names = {"SPIN", "YIELD", "PARK"})
    void retryStopsOnConsumerFailureAndOnInterrupt(BackpressurePolicy policy) throws Exception {
        for (boolean interrupt : new boolean[]{false, true}) {
            var queue = new MpscRingBuffer(1);
            assertTrue(queue.offer(1, 2));
            var failure = new AtomicReference<Throwable>();
            var outcome = new AtomicReference<Throwable>();
            var full = new CountDownLatch(1);
            var sender = new BackpressureSender(policy, failure, full::countDown);
            Thread producer = Thread.ofPlatform().daemon().unstarted(() -> {
                try { sender.offer(queue, 3, 4); }
                catch (Throwable error) { outcome.set(error); }
            });
            producer.start();
            try {
                assertTrue(full.await(5, TimeUnit.SECONDS));
                if (interrupt) producer.interrupt();
                else failure.set(new IllegalStateException("Consumer failed"));
                assertTrue(producer.join(Duration.ofSeconds(2)));
                assertInstanceOf(CancellationException.class, outcome.get());
                if (!interrupt) assertSame(failure.get(), outcome.get().getCause());
            } finally {
                producer.interrupt(); producer.join(1000);
            }
        }
    }

    @ParameterizedTest
    @EnumSource(BackpressurePolicy.class)
    void allConfigurationsPreserveAcceptedIdsAndSeparateMetrics(BackpressurePolicy policy) throws Exception {
        for (int producers : new int[]{1, 4}) for (Load load : Load.values()) for (Pass pass : Pass.values()) {
            var config = new Config(producers, 4096, policy, load, pass, 1_000_000, 64, 0, 16);
            Trial trial = run(config);
            assertEquals(4096, trial.accepted() + trial.rejected());
            assertEquals(trial.accepted(), trial.consumed());
            assertTrue(trial.throughput() > 0);
            if (policy != BackpressurePolicy.REJECT) assertEquals(0, trial.rejected());
            else assertEquals(trial.rejected(), trial.full());
            if (pass == Pass.THROUGHPUT) {
                assertEquals(0, trial.waitNanos().length);
                assertEquals(-1, trial.maxOccupancyObserved());
            } else {
                assertEquals(trial.accepted(), trial.waitNanos().length);
                assertEquals(trial.accepted(), trial.e2eNanos().length);
                assertTrue(trial.maxOccupancyObserved() >= 0 && trial.maxOccupancyObserved() <= 1024);
            }
            assertEquals(load == Load.SCHEDULED ? 4096 : 0, trial.lagNanos().length);
            String[] columns = row(config, trial, 5).strip().split(",");
            assertEquals(HEADER.strip().split(",").length, columns.length);
            assertEquals("measurement", columns[4]);
            assertEquals("0", columns[columns.length - 1]);
        }
    }

    @Test
    void consumerFailureAbortsTrialRatherThanPublishingSuccess() {
        var config = new Config(4, 4096, BackpressurePolicy.SPIN, Load.CLOSED, Pass.THROUGHPUT, 1, 64, 0, 16);
        assertTimeoutPreemptively(Duration.ofSeconds(5), () ->
                assertThrows(IllegalStateException.class,
                        () -> run(config, () -> { throw new IllegalStateException("Injected consumer failure"); })));
    }

    @Test
    void percentileUsesNearestRankAndMarksEmptyPopulation() {
        long[] values = {40, 10, 30, 20};
        assertEquals(20, percentile(values, .5));
        assertEquals(40, percentile(values, .999));
        assertArrayEquals(new long[]{40, 10, 30, 20}, values);
        assertEquals(-1, percentile(new long[0], .99));
    }

    @Test
    void invalidConfigAndExistingOutputAreRejected(@TempDir Path existing) {
        assertThrows(IllegalArgumentException.class,
                () -> new Config(3, 4096, BackpressurePolicy.SPIN, Load.CLOSED, Pass.THROUGHPUT, 1, 64, 0, 16));
        assertThrows(FileAlreadyExistsException.class,
                () -> main(new String[]{existing.toString()}));
    }
}
