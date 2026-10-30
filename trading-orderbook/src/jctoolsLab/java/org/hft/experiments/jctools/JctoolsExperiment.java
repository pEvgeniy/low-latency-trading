package org.hft.experiments.jctools;

import com.sun.management.ThreadMXBean;
import org.jctools.queues.MpscArrayQueue;

import java.io.File;
import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Reference-delivery correctness and allocations; no throughput/latency comparison. */
public final class JctoolsExperiment {
    static final int PRODUCERS = 4;
    static final int MESSAGES = 100_000;
    private static final int WORKER_TIMEOUT_SECONDS = 15;
    private JctoolsExperiment() { }

    static long bid(int producer, long sequence) { return ((long) producer << 32) | sequence; }

    static final class Audit {
        final long[] next = new long[PRODUCERS];
        long count;

        void accept(Quote quote) {
            int producer = (int) (quote.bid() >>> 32);
            long sequence = quote.bid() & 0xffff_ffffL;
            if (producer < 0 || producer >= PRODUCERS || sequence != next[producer]
                    || quote.ask() != quote.bid() + 1) {
                throw new IllegalStateException("loss, duplicate, producer order or payload violation");
            }
            next[producer]++;
            count++;
        }
    }

    record Result(long consumed, long[] perProducer, long[] allocatedBytes) { }

    static Result run(int warmup, int measured, boolean relaxed, ThreadMXBean allocations) throws Exception {
        if (warmup < 0 || measured <= 0 || (allocations != null && warmup == 0)) {
            throw new IllegalArgumentException("positive measurement and allocation warmup required");
        }
        long perProducer = (long) warmup + measured;
        if (perProducer > 0xffff_ffffL) throw new IllegalArgumentException("sequence exceeds payload encoding");
        var channel = new JctoolsQuoteChannel();
        var audit = new Audit();
        var failure = new AtomicReference<Throwable>();
        var warmedProducers = new CountDownLatch(PRODUCERS);
        var warmedConsumer = new CountDownLatch(1);
        var start = new CountDownLatch(1);
        Thread[] workers = new Thread[PRODUCERS + 1];
        long[] bytes = new long[workers.length];
        Arrays.fill(bytes, -1);

        for (int p = 0; p < PRODUCERS; p++) {
            int producer = p;
            workers[p] = worker("jctools-producer-" + p, failure, () -> {
                prime(allocations);
                publish(channel, producer, 0, warmup, failure);
                warmedProducers.countDown();
                await(start, failure);
                long before = allocated(allocations);
                publish(channel, producer, warmup, perProducer, failure);
                if (allocations != null) bytes[producer] = delta(allocations, before);
            });
        }
        workers[PRODUCERS] = worker("jctools-consumer", failure, () -> {
            prime(allocations);
            consume(channel, audit, (long) warmup * PRODUCERS, relaxed, failure);
            warmedConsumer.countDown();
            await(start, failure);
            long before = allocated(allocations);
            consume(channel, audit, perProducer * PRODUCERS, relaxed, failure);
            if (allocations != null) bytes[PRODUCERS] = delta(allocations, before);
        });

        try {
            for (Thread worker : workers) worker.start();
            await(warmedProducers, failure);
            await(warmedConsumer, failure);
            start.countDown();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WORKER_TIMEOUT_SECONDS);
            for (Thread worker : workers) join(worker, deadline);
            checkRunning(failure);
        } finally {
            start.countDown();
            for (Thread worker : workers) worker.interrupt();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            Exception problem = null;
            for (Thread worker : workers) {
                try { join(worker, deadline); }
                catch (Exception ex) {
                    if (problem == null) problem = ex; else problem.addSuppressed(ex);
                }
            }
            if (problem != null) throw problem;
        }
        if (audit.count != perProducer * PRODUCERS) throw new IllegalStateException("incomplete stream");
        for (long count : audit.next) if (count != perProducer) throw new IllegalStateException("incomplete source");
        if (allocations != null) {
            for (long count : bytes) if (count < 0) throw new IllegalStateException("invalid allocation counter");
        }
        return new Result(audit.count, audit.next.clone(), bytes);
    }

    private static void publish(JctoolsQuoteChannel channel, int producer, long from, long to,
                                AtomicReference<Throwable> failure) {
        for (long sequence = from; sequence < to; sequence++) {
            checkRunning(failure);
            long bid = bid(producer, sequence);
            Quote quote = new Quote(bid, bid + 1); // Exactly one object per message, outside retry loop.
            while (!channel.offer(quote)) {
                checkRunning(failure);
                Thread.onSpinWait();
            }
        }
    }

    private static void consume(JctoolsQuoteChannel channel, Audit audit, long target, boolean relaxed,
                                AtomicReference<Throwable> failure) {
        while (audit.count < target) {
            checkRunning(failure);
            Quote quote = relaxed ? channel.relaxedPoll() : channel.poll();
            if (quote == null) Thread.onSpinWait(); else audit.accept(quote);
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
        if (!latch.await(WORKER_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            checkRunning(failure);
            throw new IllegalStateException("phase timeout");
        }
        checkRunning(failure);
    }

    private static void join(Thread thread, long deadline) throws InterruptedException {
        long remaining = deadline - System.nanoTime();
        if (remaining > 0) thread.join(Math.max(1, remaining / 1_000_000));
        if (thread.isAlive()) throw new IllegalStateException("worker timeout: " + thread.getName());
    }

    private static ThreadMXBean allocationCounter() {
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

    /** Strict poll cannot be cancelled inside its publication-hole spin; bound the entire JVM. */
    static void runFork(String mode) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        // Gradle's test-worker java.class.path can contain only its bootstrap JAR.
        String classpath = Path.of(JctoolsExperiment.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                + File.pathSeparator
                + Path.of(MpscArrayQueue.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Process process = new ProcessBuilder(java, "-cp", classpath, JctoolsExperiment.class.getName(),
                "--worker", mode).inheritIO().start();
        try {
            if (!process.waitFor(60, TimeUnit.SECONDS)) throw new IllegalStateException("JCTools worker JVM timeout");
            if (process.exitValue() != 0) throw new IllegalStateException("JCTools worker JVM failed: " + process.exitValue());
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                if (!process.waitFor(5, TimeUnit.SECONDS)) throw new IllegalStateException("Worker JVM cleanup timeout");
            }
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) { runFork("allocation"); return; }
        if (args.length != 2 || !args[0].equals("--worker")
                || !(args[1].equals("correctness") || args[1].equals("allocation"))) {
            throw new IllegalArgumentException("Expected --worker correctness|allocation");
        }
        System.out.println("LLT-010.2 B - JCTools 4.0.7; capacity=1024; 4P/1C; immutable Quote; SPIN retry");
        System.out.println("JVM: " + System.getProperty("java.vm.name") + " " + System.getProperty("java.runtime.version"));
        System.out.println("OS: " + System.getProperty("os.name") + " " + System.getProperty("os.arch"));
        System.out.println("JVM args: " + ManagementFactory.getRuntimeMXBean().getInputArguments());
        for (boolean relaxed : new boolean[]{false, true}) {
            Result result = run(0, MESSAGES, relaxed, null);
            System.out.println("Correctness " + (relaxed ? "relaxedPoll" : "poll") + ": published=400000 consumed="
                    + result.consumed + " perProducer=" + Arrays.toString(result.perProducer)
                    + " lost=0 duplicates=0 orderViolations=0 payloadViolations=0");
        }
        if (args[1].equals("correctness")) return;
        var allocations = allocationCounter();
        for (int trial = 0; trial < 5; trial++) {
            Result result = run(100_000, MESSAGES, false, allocations);
            System.out.println("J-007 trial " + trial + ": warmup=400000 measured=400000 consumed=" + result.consumed
                    + "; bytes[P0,P1,P2,P3,C]=" + Arrays.toString(result.allocatedBytes)
                    + "; producer B/message=" + result.allocatedBytes[0] / (double) MESSAGES + ","
                    + result.allocatedBytes[1] / (double) MESSAGES + ","
                    + result.allocatedBytes[2] / (double) MESSAGES + ","
                    + result.allocatedBytes[3] / (double) MESSAGES);
        }
    }
}
