package org.hft.marketdata.disruptor;

import com.lmax.disruptor.BusySpinWaitStrategy;
import com.lmax.disruptor.ExceptionHandler;
import com.lmax.disruptor.InsufficientCapacityException;
import com.lmax.disruptor.RingBuffer;
import com.lmax.disruptor.dsl.Disruptor;
import com.lmax.disruptor.dsl.ProducerType;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

/** Owns the graph, journal and processor threads. Construct before starting producers. */
public final class QuotePipeline implements AutoCloseable {
    public static final int CAPACITY = 1024;
    public static final int SOURCES = 2;
    private static final long CLEANUP_GRACE_NANOS = Duration.ofSeconds(1).toNanos();
    private final AtomicReference<Throwable> failure = new AtomicReference<>();
    private final AtomicInteger publishing = new AtomicInteger();
    private final List<Thread> consumers = new ArrayList<>(3);
    private final JournalHandler journal;
    private final ValidationHandler validation = new ValidationHandler(SOURCES, CAPACITY);
    private final StrategyHandler strategy = new StrategyHandler(SOURCES, validation);
    private final QuotePublisher[] publishers = new QuotePublisher[SOURCES];
    private final Disruptor<QuoteEvent> disruptor;
    private final RingBuffer<QuoteEvent> ring;
    private final long shutdownNanos;
    private volatile boolean closing;
    private boolean closed;
    private Result result;

    public record Result(long journaled, long processed, long rejected, long crossedQuotes,
                         long bestBid, long bestAsk) { }

    public QuotePipeline(Path journalFile, Duration shutdownTimeout) throws IOException {
        shutdownNanos = Objects.requireNonNull(shutdownTimeout).toNanos();
        if (shutdownNanos <= 0) throw new IllegalArgumentException("positive shutdown timeout required");
        journal = new JournalHandler(Objects.requireNonNull(journalFile));
        disruptor = new Disruptor<>(QuoteEvent::new, CAPACITY, this::newConsumerThread,
                ProducerType.MULTI, new BusySpinWaitStrategy());
        disruptor.setDefaultExceptionHandler(new ProcessorExceptionHandler());
        disruptor.handleEventsWith(journal, validation).then(strategy);
        for (int i = 0; i < SOURCES; i++) publishers[i] = new QuotePublisher(this, i);
        try { ring = disruptor.start(); }
        catch (RuntimeException | Error ex) {
            disruptor.halt();
            try { journal.close(); } catch (IOException closeFailure) { ex.addSuppressed(closeFailure); }
            throw ex;
        }
    }

    /** Repeated calls return the same thread-confined publisher for this source. */
    public QuotePublisher publisher(int sourceId) {
        if (sourceId < 0 || sourceId >= SOURCES) throw new IllegalArgumentException("unknown source");
        return publishers[sourceId];
    }

    void publish(int source, long localSequence, long bid, long ask) throws InterruptedException {
        publishing.incrementAndGet();
        try {
            long sequence = claimSlot();
            try {
                QuoteEvent event = ring.get(sequence);
                event.producerId = source;
                event.localSequence = localSequence;
                event.bid = bid;
                event.ask = ask;
            } finally { ring.publish(sequence); }
        } finally { publishing.decrementAndGet(); }
    }

    private long claimSlot() throws InterruptedException {
        for (;;) {
            checkFailure();
            if (closing) throw new IllegalStateException("Pipeline is closing");
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            try {
                return ring.tryNext();
            } catch (InsufficientCapacityException full) {
                Thread.onSpinWait();
            }
        }
    }

    private void checkFailure() {
        Throwable ex = failure.get();
        if (ex != null) throw new IllegalStateException("Market-data pipeline failed", ex);
    }

    /** Available only after a successful drain and shutdown; immutable and safe to share. */
    public synchronized Result result() {
        if (!closed || result == null) throw new IllegalStateException("No successfully drained result");
        return result;
    }

    /** Stops admission, completes admitted publications, drains Strategy, then closes the journal. */
    @Override
    public synchronized void close() throws Exception {
        if (closed) { checkFailure(); return; }
        closing = true;
        long deadline = System.nanoTime() + shutdownNanos;
        Exception problem = null;
        try {
            drain(deadline);
        } catch (Exception ex) {
            problem = ex;
        } finally {
            problem = stopConsumers(deadline, problem);
            closed = true;
        }
        if (problem != null) {
            failure.compareAndSet(null, problem);
            throw problem;
        }
        checkFailure();
        result = strategy.result(journal.recorded(), validation.rejected());
    }

    private void drain(long deadline) throws InterruptedException {
        while (publishing.get() != 0) waitForProgress(deadline);
        long lastPublished = ring.getCursor();
        while (disruptor.getSequenceValueFor(strategy) < lastPublished) waitForProgress(deadline);
        checkFailure();
    }

    private Exception stopConsumers(long deadline, Exception problem) {
        disruptor.halt();
        if (problem != null) interruptConsumers();
        problem = joinConsumers(deadline, problem);
        try {
            journal.close();
        } catch (IOException ex) {
            problem = appendFailure(problem, ex);
        }
        // Closing the channel and interrupting cancel I/O on the exceptional path.
        if (consumers.stream().anyMatch(Thread::isAlive)) {
            interruptConsumers();
            problem = joinConsumers(System.nanoTime() + CLEANUP_GRACE_NANOS, problem);
        }
        return problem;
    }

    private Exception joinConsumers(long deadline, Exception problem) {
        for (Thread consumer : consumers) {
            try {
                long remaining = deadline - System.nanoTime();
                if (remaining > 0) consumer.join(Math.max(1, remaining / 1_000_000));
                if (consumer.isAlive()) throw new IllegalStateException("Processor shutdown timeout");
            } catch (InterruptedException | IllegalStateException ex) {
                problem = appendFailure(problem, ex);
            }
        }
        return problem;
    }

    private void interruptConsumers() {
        for (Thread consumer : consumers) consumer.interrupt();
    }

    private static Exception appendFailure(Exception first, Exception next) {
        if (first == null) return next;
        first.addSuppressed(next);
        return first;
    }

    private void waitForProgress(long deadline) throws InterruptedException {
        checkFailure();
        if (Thread.interrupted()) throw new InterruptedException();
        if (System.nanoTime() - deadline >= 0) throw new IllegalStateException("Pipeline drain timeout");
        LockSupport.parkNanos(100_000);
    }

    private Thread newConsumerThread(Runnable processor) {
        Thread thread = new Thread(() -> {
            try { processor.run(); }
            catch (Throwable ex) { failure.compareAndSet(null, ex); }
        }, "market-data-" + consumers.size());
        consumers.add(thread);
        return thread;
    }

    private final class ProcessorExceptionHandler implements ExceptionHandler<QuoteEvent> {
        @Override public void handleEventException(Throwable ex, long sequence, QuoteEvent event) { stop(ex); }
        @Override public void handleOnStartException(Throwable ex) { stop(ex); }
        @Override public void handleOnShutdownException(Throwable ex) { stop(ex); }

        private void stop(Throwable ex) {
            failure.compareAndSet(null, ex);
            throw new IllegalStateException("Market-data processor failed", ex);
        }
    }
}
