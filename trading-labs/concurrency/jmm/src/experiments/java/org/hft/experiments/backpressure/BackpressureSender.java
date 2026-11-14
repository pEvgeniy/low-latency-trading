package org.hft.experiments.backpressure;

import org.hft.concurrent.MpscRingBuffer;

import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

/** One instance per producer; wraps the unchanged public offer. */
public final class BackpressureSender {
    public static final long PARK_NANOS = 10_000;
    private final BackpressurePolicy policy;
    private final AtomicReference<Throwable> failure;
    private final Runnable firstFull;
    private long fullAttempts;

    public BackpressureSender(BackpressurePolicy policy, AtomicReference<Throwable> failure) {
        this(policy, failure, null);
    }

    BackpressureSender(BackpressurePolicy policy, AtomicReference<Throwable> failure, Runnable firstFull) {
        this.policy = Objects.requireNonNull(policy);
        this.failure = Objects.requireNonNull(failure);
        this.firstFull = firstFull;
    }

    public boolean offer(MpscRingBuffer queue, long bid, long ask) {
        for (;;) {
            checkRunning(failure);
            if (queue.offer(bid, ask)) return true;
            fullAttempts++;
            if (fullAttempts == 1 && firstFull != null) firstFull.run();
            switch (policy) {
                case REJECT -> { return false; }
                case SPIN -> Thread.onSpinWait();
                case YIELD -> Thread.yield();
                case PARK -> LockSupport.parkNanos(PARK_NANOS);
            }
        }
    }

    /** Read after joining the owner thread. Counts false offer returns, not failed CAS. */
    public long fullAttempts() { return fullAttempts; }

    static void checkRunning(AtomicReference<Throwable> failure) {
        if (Thread.currentThread().isInterrupted() || failure.get() != null) {
            var cancelled = new CancellationException("Backpressure trial cancelled");
            if (failure.get() != null) cancelled.initCause(failure.get());
            throw cancelled;
        }
    }
}
