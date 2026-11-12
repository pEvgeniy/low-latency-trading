package org.hft.marketdata.agrona;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Application lifecycle around an MPSC quote channel. Multiple source threads call
 * publish; one owned consumer polls and updates the state of one instrument.
 * Publication acknowledges enqueueing, not processing. No network or trading execution.
 */
public final class AgronaQuoteService implements AutoCloseable {
    private final LatestQuoteHandler handler = new LatestQuoteHandler();
    private final AgronaQuoteChannel channel = new AgronaQuoteChannel(handler);
    private final AtomicReference<Throwable> failure = new AtomicReference<>();
    private final AtomicInteger publishing = new AtomicInteger();
    private final Thread consumer;
    private final Duration shutdownTimeout;
    private volatile boolean closing;
    private volatile boolean aborting;
    private boolean closed;
    private Summary summary;

    public record Summary(long received, long rejected, long quoteChanges, long lastBid, long lastAsk) { }

    public AgronaQuoteService(Duration shutdownTimeout) {
        this.shutdownTimeout = Objects.requireNonNull(shutdownTimeout);
        if (shutdownTimeout.isZero() || shutdownTimeout.isNegative()) {
            throw new IllegalArgumentException("Positive shutdown timeout required");
        }
        shutdownTimeout.toNanos(); // Reject unrepresentable timeouts before starting a thread.
        consumer = new Thread(this::consume, "agrona-quote-consumer");
        consumer.start();
    }

    /** SPIN under backpressure. Interruption, consumer failure or close cancels waiting. */
    public void publish(long bid, long ask) throws InterruptedException {
        publishing.incrementAndGet();
        try {
            for (;;) {
                checkFailure();
                if (closing) throw new IllegalStateException("Quote service is closing");
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                if (channel.offer(bid, ask)) return;
                Thread.onSpinWait();
            }
        } finally {
            publishing.decrementAndGet();
        }
    }

    private void consume() {
        try {
            while (!aborting) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Consumer interrupted");
                int read = channel.poll(256);
                // Only stable positions after admission is stopped and active offers completed
                // prove drain. poll()==0 alone could be a pending claim or end padding.
                if (closing && publishing.get() == 0
                        && channel.consumerPosition() == channel.producerPosition()) return;
                if (read == 0) Thread.onSpinWait();
            }
        } catch (Throwable ex) {
            failure.compareAndSet(null, ex);
        }
    }

    /** Immutable final state, available only after successful close. */
    public synchronized Summary summary() {
        if (summary == null) throw new IllegalStateException("Quote service has not drained successfully");
        return summary;
    }

    /** Stop admission and let the consumer drain before terminating; bounded abort on failure. */
    @Override
    public synchronized void close() throws InterruptedException {
        if (closed) {
            checkFailure();
            return;
        }
        closing = true;
        try {
            consumer.join(shutdownTimeout);
            if (consumer.isAlive()) throw new IllegalStateException("Quote service drain timeout");
            checkFailure();
            summary = handler.summary();
        } catch (InterruptedException | RuntimeException ex) {
            failure.compareAndSet(null, ex);
            abortConsumer(ex);
            throw ex;
        } finally {
            closed = true;
        }
    }

    private void abortConsumer(Exception original) {
        aborting = true;
        consumer.interrupt();
        try {
            consumer.join(1000);
            if (consumer.isAlive()) original.addSuppressed(new IllegalStateException("Consumer cleanup timeout"));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            original.addSuppressed(interrupted);
        }
    }

    private void checkFailure() {
        Throwable ex = failure.get();
        if (ex != null) throw new IllegalStateException("Quote consumer failed", ex);
    }
}
