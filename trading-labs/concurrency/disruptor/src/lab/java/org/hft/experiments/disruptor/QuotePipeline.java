package org.hft.experiments.disruptor;

import com.lmax.disruptor.*;
import com.lmax.disruptor.dsl.Disruptor;
import com.lmax.disruptor.dsl.ProducerType;
import com.sun.management.ThreadMXBean;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/** Testable multicast graph. Handler state is thread-confined; inspect it only after close. */
final class QuotePipeline implements AutoCloseable {
    static final int CAPACITY = 1024;
    static final int PRODUCERS = 2;
    static final long TIMEOUT_SECONDS = 30;
    final AtomicReference<Throwable> failure = new AtomicReference<>();
    final Journal journal = new Journal();
    final Validation validation = new Validation();
    final Strategy strategy = new Strategy();
    final Handler[] handlers = {journal, validation, strategy};
    final List<Thread> consumers = new ArrayList<>();
    final Disruptor<QuoteEvent> disruptor;
    final RingBuffer<QuoteEvent> ring;
    final Gate gate;
    final ThreadMXBean allocations;
    final long warmupTotal;
    final long total;
    volatile boolean closed;

    /** Gate blocks a selected handler at sequence zero, before processing and acknowledgement. */
    static final class Gate {
        final int handler;
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicLong strategyEntered = new AtomicLong(-1);
        Gate(int handler) { this.handler = handler; }
    }

    QuotePipeline(long warmupTotal, long total, ThreadMXBean allocations, Gate gate) {
        if (warmupTotal < 0 || total <= warmupTotal || (allocations != null && warmupTotal == 0)) {
            throw new IllegalArgumentException("positive measurement and allocation warmup required");
        }
        this.warmupTotal = warmupTotal;
        this.total = total;
        this.allocations = allocations;
        this.gate = gate;
        disruptor = new Disruptor<>(QuoteEvent::new, CAPACITY, runnable -> {
            Thread thread = new Thread(() -> {
                try { runnable.run(); }
                catch (Throwable ex) { failure.compareAndSet(null, ex); }
            }, "quote-consumer-" + consumers.size());
            consumers.add(thread);
            return thread;
        }, ProducerType.MULTI, new BusySpinWaitStrategy());
        disruptor.setDefaultExceptionHandler(new ExceptionHandler<QuoteEvent>() {
            private void fail(Throwable ex) {
                failure.compareAndSet(null, ex);
                throw new IllegalStateException("Disruptor worker failed", ex);
            }
            public void handleEventException(Throwable ex, long sequence, QuoteEvent event) { fail(ex); }
            public void handleOnStartException(Throwable ex) { fail(ex); }
            public void handleOnShutdownException(Throwable ex) { fail(ex); }
        });
        disruptor.handleEventsWith(journal, validation).then(strategy);
        ring = disruptor.start();
    }

    /** Explicit try-claim/retry keeps failure and interruption observable under backpressure. */
    void publish(int producer, long localSequence) {
        long sequence;
        for (;;) {
            checkRunning();
            try { sequence = ring.tryNext(); break; }
            catch (InsufficientCapacityException full) { Thread.onSpinWait(); }
        }
        // No fallible user callback between claim and publish; every claimed slot is published.
        try {
            QuoteEvent event = ring.get(sequence);
            event.producerId = producer;
            event.localSequence = localSequence;
            event.bid = bid(producer, localSequence);
            event.ask = event.bid + 1;
        } finally { ring.publish(sequence); }
    }

    static long bid(int producer, long local) { return ((long) producer << 48) + local; }

    void checkRunning() {
        Throwable ex = failure.get();
        if (ex != null) throw new IllegalStateException("worker failure", ex);
        if (closed || Thread.currentThread().isInterrupted()) throw new IllegalStateException("cancelled");
    }

    void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        while (!condition.getAsBoolean()) {
            checkRunning();
            if (System.nanoTime() >= deadline) throw new IllegalStateException("pipeline timeout");
            Thread.onSpinWait();
        }
        checkRunning();
    }

    long sequence(Handler handler) { return disruptor.getSequenceValueFor(handler); }

    void drain(long count) { await(() -> sequence(strategy) >= count - 1); }

    abstract class Handler implements EventHandler<QuoteEvent> {
        final long[] next = new long[PRODUCERS];
        // Single writer per array. Strategy reads via the dependency sequence barriers.
        final long[] completed = new long[CAPACITY];
        long count;
        long beforeBytes = -1;
        long allocatedBytes = -1;

        Handler() { Arrays.fill(completed, -1); }

        @Override public void onStart() {
            if (allocations != null) {
                for (int i = 0; i < 100; i++) allocations.getCurrentThreadAllocatedBytes();
            }
        }

        @Override public final void onEvent(QuoteEvent event, long sequence, boolean endOfBatch)
                throws InterruptedException {
            int index = this == journal ? 0 : this == validation ? 1 : 2;
            if (gate != null && index == 2) gate.strategyEntered.set(sequence);
            if (gate != null && gate.handler == index && sequence == 0) {
                gate.entered.countDown();
                if (!gate.release.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("gate timeout");
                }
            }
            process(event, sequence);
            completed[(int) sequence & (CAPACITY - 1)] = sequence;
            count++;
            if (allocations != null) {
                // Baseline after the last warmup event, end after the last measured event.
                if (sequence == warmupTotal - 1) beforeBytes = allocations.getCurrentThreadAllocatedBytes();
                if (sequence == total - 1) allocatedBytes = allocations.getCurrentThreadAllocatedBytes() - beforeBytes;
            }
        }

        void audit(QuoteEvent event, long sequence) {
            if (sequence != count || event.producerId < 0 || event.producerId >= PRODUCERS) {
                throw new IllegalStateException("global sequence or producer ID violation");
            }
            int p = (int) event.producerId;
            if (event.localSequence != next[p] || event.bid != bid(p, event.localSequence)
                    || event.ask != event.bid + 1) {
                throw new IllegalStateException("producer order, duplicate, lost event or payload violation");
            }
            next[p]++;
        }

        abstract void process(QuoteEvent event, long sequence);
    }

    final class Journal extends Handler {
        @Override void process(QuoteEvent event, long sequence) { audit(event, sequence); }
    }

    final class Validation extends Handler {
        @Override void process(QuoteEvent event, long sequence) { audit(event, sequence); }
    }

    final class Strategy extends Handler {
        @Override void process(QuoteEvent event, long sequence) {
            int slot = (int) sequence & (CAPACITY - 1);
            if (journal.completed[slot] != sequence || validation.completed[slot] != sequence) {
                throw new IllegalStateException("dependency violation");
            }
            audit(event, sequence);
        }
    }

    @Override public void close() throws InterruptedException {
        closed = true;
        if (gate != null) gate.release.countDown();
        disruptor.halt();
        // Interrupt also releases a test gate if a test aborted. Join publishes handler results.
        for (Thread thread : consumers) thread.interrupt();
        for (Thread thread : consumers) {
            thread.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
            if (thread.isAlive()) throw new IllegalStateException("consumer did not stop");
        }
    }
}
