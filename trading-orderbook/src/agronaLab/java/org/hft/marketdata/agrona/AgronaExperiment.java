package org.hft.marketdata.agrona;

import com.sun.management.ThreadMXBean;
import org.agrona.MutableDirectBuffer;
import org.agrona.concurrent.MessageHandler;
import org.agrona.concurrent.ringbuffer.RingBufferDescriptor;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Fixed workload and allocation probe of the same channel tested by JUnit; not a throughput benchmark. */
public final class AgronaExperiment {
    static final int PRODUCERS = 4;
    static final int MESSAGES_PER_PRODUCER = 100_000;
    static final long TIMEOUT_SECONDS = 30;
    private AgronaExperiment() { }

    static long bid(int producer, long sequence) { return ((long) producer << 32) | sequence; }

    /** Single consumer owns all mutable audit state. Coordinator reads it only after join. */
    static final class Audit implements MessageHandler {
        final long[] next = new long[PRODUCERS];
        long count;

        @Override public void onMessage(int type, MutableDirectBuffer buffer, int offset, int length) {
            if (type != AgronaQuoteChannel.MESSAGE_TYPE_ID || length != AgronaQuoteChannel.PAYLOAD_BYTES) {
                throw new IllegalStateException("unexpected frame type/length");
            }
            long bid = buffer.getLong(offset, AgronaQuoteChannel.BYTE_ORDER);
            long ask = buffer.getLong(offset + Long.BYTES, AgronaQuoteChannel.BYTE_ORDER);
            int producer = (int) (bid >>> 32);
            long sequence = bid & 0xffff_ffffL;
            if (producer < 0 || producer >= PRODUCERS || sequence != next[producer] || ask != bid + 1) {
                throw new IllegalStateException("loss, duplicate, ordering or payload violation");
            }
            next[producer]++;
            count++;
        }
    }

    record Result(long consumed, long[] perProducer, long[] allocatedBytes) { }

    static Result run(int warmupPerProducer, int measuredPerProducer, ThreadMXBean allocations) throws Exception {
        if (warmupPerProducer < 0 || measuredPerProducer <= 0
                || (allocations != null && warmupPerProducer == 0)) throw new IllegalArgumentException();
        long perProducer = (long) warmupPerProducer + measuredPerProducer;
        if (perProducer > 0xffff_ffffL) throw new IllegalArgumentException("sequence exceeds payload encoding");
        long warmupTotal = (long) warmupPerProducer * PRODUCERS;
        long total = perProducer * PRODUCERS;
        Audit audit = new Audit();
        AgronaQuoteChannel channel = new AgronaQuoteChannel(audit);
        var failure = new AtomicReference<Throwable>();
        var warmedProducers = new CountDownLatch(PRODUCERS);
        var warmedConsumer = new CountDownLatch(1);
        var measurementStart = new CountDownLatch(1);
        Thread[] workers = new Thread[PRODUCERS + 1];
        long[] bytes = new long[workers.length];
        Arrays.fill(bytes, -1);

        for (int p = 0; p < PRODUCERS; p++) {
            final int producer = p;
            workers[p] = worker("agrona-producer-" + p, failure, () -> {
                prime(allocations);
                publish(channel, producer, 0, warmupPerProducer, failure);
                warmedProducers.countDown();
                await(measurementStart, failure);
                long before = allocated(allocations);
                publish(channel, producer, warmupPerProducer, perProducer, failure);
                if (allocations != null) bytes[producer] = delta(allocations, before);
            });
        }
        workers[PRODUCERS] = worker("agrona-consumer", failure, () -> {
            prime(allocations);
            consume(channel, audit, warmupTotal, failure);
            warmedConsumer.countDown();
            await(measurementStart, failure);
            long before = allocated(allocations);
            consume(channel, audit, total, failure);
            if (allocations != null) bytes[PRODUCERS] = delta(allocations, before);
        });

        try {
            for (Thread worker : workers) worker.start();
            await(warmedProducers, failure);
            await(warmedConsumer, failure);
            measurementStart.countDown();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
            for (Thread worker : workers) join(worker, deadline);
            checkRunning(failure);
        } finally {
            measurementStart.countDown();
            for (Thread worker : workers) worker.interrupt();
            long cleanupDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            Exception problem = null;
            for (Thread worker : workers) {
                try { join(worker, cleanupDeadline); }
                catch (Exception ex) {
                    if (problem == null) problem = ex; else problem.addSuppressed(ex);
                }
            }
            if (problem != null) throw problem;
        }
        if (audit.count != total) throw new IllegalStateException("incomplete delivery");
        for (long count : audit.next) {
            if (count != perProducer) throw new IllegalStateException("incomplete producer");
        }
        if (allocations != null) {
            for (long count : bytes) if (count < 0) throw new IllegalStateException("invalid allocation counter");
        }
        return new Result(audit.count, audit.next.clone(), bytes);
    }

    private static void publish(AgronaQuoteChannel channel, int producer, long from, long to,
                                AtomicReference<Throwable> failure) {
        for (long sequence = from; sequence < to; sequence++) {
            long bid = bid(producer, sequence);
            checkRunning(failure);
            while (!channel.offer(bid, bid + 1)) {
                checkRunning(failure);
                Thread.onSpinWait();
            }
        }
    }

    private static void consume(AgronaQuoteChannel channel, Audit audit, long target,
                                AtomicReference<Throwable> failure) {
        while (audit.count < target) {
            checkRunning(failure);
            if (channel.poll(256) == 0) Thread.onSpinWait();
        }
    }

    private static void checkRunning(AtomicReference<Throwable> failure) {
        Throwable ex = failure.get();
        if (ex != null) throw new IllegalStateException("worker failed", ex);
        if (Thread.currentThread().isInterrupted()) throw new IllegalStateException("worker cancelled");
    }

    @FunctionalInterface private interface Task { void run() throws Exception; }

    private static Thread worker(String name, AtomicReference<Throwable> failure, Task task) {
        return new Thread(() -> {
            try { task.run(); }
            catch (Throwable ex) { failure.compareAndSet(null, ex); }
        }, name);
    }

    private static void await(CountDownLatch latch, AtomicReference<Throwable> failure) throws InterruptedException {
        if (!latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            checkRunning(failure);
            throw new IllegalStateException("phase timeout");
        }
        checkRunning(failure);
    }

    private static void join(Thread worker, long deadline) throws InterruptedException {
        long remaining = deadline - System.nanoTime();
        if (remaining > 0) worker.join(Math.max(1, remaining / 1_000_000));
        if (worker.isAlive()) throw new IllegalStateException("worker timeout: " + worker.getName());
    }

    static ThreadMXBean allocationCounter() {
        if (!(ManagementFactory.getThreadMXBean() instanceof ThreadMXBean bean)
                || !bean.isThreadAllocatedMemorySupported()) {
            throw new UnsupportedOperationException("thread allocation counters unavailable");
        }
        if (!bean.isThreadAllocatedMemoryEnabled()) bean.setThreadAllocatedMemoryEnabled(true);
        return bean;
    }

    private static long allocated(ThreadMXBean bean) {
        if (bean == null) return -1;
        long bytes = bean.getCurrentThreadAllocatedBytes();
        if (bytes < 0) throw new IllegalStateException("allocation counter unavailable");
        return bytes;
    }

    private static long delta(ThreadMXBean bean, long before) {
        long bytes = allocated(bean) - before;
        if (bytes < 0) throw new IllegalStateException("allocation counter went backwards");
        return bytes;
    }

    private static void prime(ThreadMXBean bean) {
        for (int i = 0; i < 100; i++) allocated(bean);
    }

    public static void main(String[] args) throws Exception {
        var allocations = allocationCounter();
        System.out.println("LLT-010.2 A - Agrona 2.6.1; 4P/1C; type=1; direct buffer; SPIN retry");
        System.out.println("Data bytes=" + AgronaQuoteChannel.DATA_CAPACITY + "; trailer bytes="
                + RingBufferDescriptor.TRAILER_LENGTH + "; payload bytes=" + AgronaQuoteChannel.PAYLOAD_BYTES);
        System.out.println("JVM: " + System.getProperty("java.vm.name") + " " + System.getProperty("java.runtime.version"));
        System.out.println("OS: " + System.getProperty("os.name") + " " + System.getProperty("os.arch"));
        System.out.println("JVM args: " + ManagementFactory.getRuntimeMXBean().getInputArguments());
        Result correctness = run(0, MESSAGES_PER_PRODUCER, null);
        System.out.println("Correctness: published=400000 consumed=" + correctness.consumed
                + " perProducer=" + Arrays.toString(correctness.perProducer)
                + " lost=0 duplicates=0 orderViolations=0 payloadViolations=0");
        for (int trial = 0; trial < 5; trial++) {
            Result result = run(100_000, MESSAGES_PER_PRODUCER, allocations);
            System.out.println("A-008 allocation trial " + trial + ": warmup=400000 measured=400000 consumed="
                    + result.consumed + "; bytes[P0,P1,P2,P3,C]=" + Arrays.toString(result.allocatedBytes));
        }
    }
}
