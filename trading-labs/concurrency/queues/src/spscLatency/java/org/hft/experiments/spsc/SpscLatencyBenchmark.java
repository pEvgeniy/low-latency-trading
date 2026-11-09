package org.hft.experiments.spsc;

import com.sun.management.ThreadMXBean;
import org.hft.concurrent.SpscRingBuffer;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;

/** Sampled attempt-to-receive latency of the timestamp-instrumented queue; closed-loop workload. */
public final class SpscLatencyBenchmark {
    private static final int SAMPLE_EVERY = 8;
    private static final String HEADER = "phase,iteration,messages,samples,invalid,p50,p90,p99,p999,p9999,max,durationNanos,fullRetries,emptyPolls,producerBytes,consumerBytes,gcCollections\n";

    private record Result(int samples, long invalid, long p50, long p90, long p99, long p999,
                          long p9999, long max, long duration, long full, long empty, long producerBytes,
                          long consumerBytes, long gcCollections) {
        String csv(String phase, int iteration, int messages) {
            return phase + "," + iteration + "," + messages + "," + samples + "," + invalid + "," + p50 + ","
                    + p90 + "," + p99 + "," + p999 + "," + p9999 + "," + max + "," + duration + ","
                    + full + "," + empty + "," + producerBytes + "," + consumerBytes + "," + gcCollections + "\n";
        }
    }

    private SpscLatencyBenchmark() { }

    public static void main(String[] args) throws Exception {
        if (args.length != 0 && args.length != 6) {
            throw new IllegalArgumentException("Usage: [messages warmups measurements high|low batchGapNanos outputDir]");
        }
        int messages = args.length == 0 ? 10_000_000 : Integer.parseInt(args[0]);
        int warmups = args.length == 0 ? 5 : Integer.parseInt(args[1]);
        int measurements = args.length == 0 ? 10 : Integer.parseInt(args[2]);
        String load = args.length == 0 ? "high" : args[3];
        long gap = args.length == 0 ? 800 : Long.parseLong(args[4]);
        if (messages <= 0 || messages % SAMPLE_EVERY != 0 || warmups < 5 || measurements < 10
                || !(load.equals("high") || load.equals("low")) || gap <= 0 || gap > 1_000_000_000L) {
            throw new IllegalArgumentException("messages must be a positive multiple of 8, warmups>=5, measurements>=10, load high|low, gap 1..1e9 ns");
        }
        Path output = Path.of(args.length == 0 ? "build/reports/spsc-latency" : args[5]).toAbsolutePath();
        Files.createDirectories(output);
        if (Files.exists(output.resolve("trials.csv"))) throw new IllegalArgumentException("Choose a new output directory");
        String environment = "java=" + System.getProperty("java.runtime.version")
                + "\nvm=" + System.getProperty("java.vm.name") + "\nos=" + System.getProperty("os.name")
                + " " + System.getProperty("os.arch") + "\njvmArgs=" + ManagementFactory.getRuntimeMXBean().getInputArguments()
                + "\ncapacity=1024\nstrideLongs=3\nsampleEvery=8\nload=" + load + "\nbatchGapNanos=" + gap + "\n";
        Files.writeString(output.resolve("environment.txt"), environment);
        long[] samples = new long[messages / SAMPLE_EVERY]; // Reused for all runs; Consumer owns it during transfer.
        StringBuilder rows = new StringBuilder(HEADER);
        ThreadMXBean allocations = allocationBean();
        // A correctness-only transfer precedes warmup and reported timing distributions.
        Result correctness = run(messages, load.equals("low"), gap, samples, allocations);
        rows.append(correctness.csv("correctness", 1, messages));
        Files.writeString(output.resolve("trials.csv"), rows);
        for (int i = 1; i <= warmups; i++) {
            rows.append(run(messages, load.equals("low"), gap, samples, allocations).csv("warmup", i, messages));
            Files.writeString(output.resolve("trials.csv"), rows);
        }
        for (int i = 1; i <= measurements; i++) {
            Result result = run(messages, load.equals("low"), gap, samples, allocations);
            if (result.producerBytes != 0 || result.consumerBytes != 0) {
                throw new IllegalStateException("Hot-path allocation counters nonzero/unavailable: "
                        + result.producerBytes + "/" + result.consumerBytes);
            }
            rows.append(result.csv("measurement", i, messages));
            Files.writeString(output.resolve("trials.csv"), rows);
            String report = String.format(Locale.ROOT,
                    "LLT-005.3 — SPSC Latency%n%nMessages: %d%nSamples: %d%nLoad: %s%nRun: %d%n%n"
                            + "p50:    %d ns%np90:    %d ns%np99:    %d ns%np99.9:  %d ns%np99.99: %d ns%nmax:    %d ns%n",
                    messages, result.samples, load, i, result.p50, result.p90, result.p99, result.p999, result.p9999, result.max);
            System.out.print(report + "\n");
            Files.writeString(output.resolve("run-" + i + ".txt"), report);
            // Sorted empirical quantile sketch, generated only after the actors have joined.
            StringBuilder quantiles = new StringBuilder("percentile,nanos\n");
            for (int p : new int[]{0, 1, 10, 25, 50, 75, 90, 95, 99}) {
                quantiles.append(p).append(',').append(p == 0 ? samples[0] : percentileSorted(samples, p, 100)).append('\n');
            }
            quantiles.append("99.9,").append(result.p999).append("\n99.99,").append(result.p9999)
                    .append("\n100,").append(result.max).append('\n');
            Files.writeString(output.resolve("quantiles-" + i + ".csv"), quantiles);
        }
        Files.writeString(output.resolve("completed.txt"), "All runs completed with valid payloads and zero measured transfer allocations.\n");
    }

    private static Result run(int messages, boolean low, long gap, long[] samples, ThreadMXBean allocations) throws Exception {
        SpscRingBuffer buffer = new SpscRingBuffer();
        SpscRingBuffer.Message target = new SpscRingBuffer.Message();
        buffer.offer(10, 11, 0);
        buffer.poll(target);
        long[] counters = {0, 0, 0, 0, -1, -1}; // Processed, invalid, FULL retries, EMPTY polls, allocated bytes.
        Throwable[] errors = new Throwable[2];
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        Thread producer = Thread.ofPlatform().daemon().name("latency-producer").unstarted(() -> {
            try {
                pin("producer");
                long id = Thread.currentThread().threadId();
                if (allocations != null) allocations.getThreadAllocatedBytes(id);
                ready.countDown();
                start.await();
                long before = allocations == null ? -1 : allocations.getThreadAllocatedBytes(id);
                long nextBatch = low ? System.nanoTime() : 0;
                long full = 0;
                for (long sequence = 1; sequence <= messages; sequence++) {
                    if (low && ((sequence - 1) & 7) == 0) {
                        while (System.nanoTime() - nextBatch < 0) Thread.onSpinWait();
                        nextBatch = System.nanoTime() + gap; // No catch-up bursts after a stall.
                    }
                    long bid = sequence * 10;
                    long timestampNanos = (sequence & 7) == 0 ? System.nanoTime() : 0;
                    while (!buffer.offer(bid, bid + 1, timestampNanos)) {
                        full++;
                        Thread.onSpinWait();
                    }
                }
                if (allocations != null) counters[4] = allocatedDelta(allocations, id, before);
                counters[2] = full;
            } catch (Throwable error) { errors[0] = error; }
            finally { ready.countDown(); }
        });
        Thread consumer = Thread.ofPlatform().daemon().name("latency-consumer").unstarted(() -> {
            try {
                pin("consumer");
                long id = Thread.currentThread().threadId();
                if (allocations != null) allocations.getThreadAllocatedBytes(id);
                ready.countDown();
                start.await();
                long before = allocations == null ? -1 : allocations.getThreadAllocatedBytes(id);
                long invalid = 0, empty = 0;
                int sampleIndex = 0;
                for (long sequence = 1; sequence <= messages; sequence++) {
                    while (!buffer.poll(target)) {
                        empty++;
                        Thread.onSpinWait();
                    }
                    long received = (sequence & 7) == 0 ? System.nanoTime() : 0;
                    long bid = target.bid(), ask = target.ask();
                    if (bid != sequence * 10 || ask != bid + 1) invalid++;
                    if ((sequence & 7) == 0) {
                        long latency = received - target.timestampNanos();
                        if (latency < 0) invalid++;
                        samples[sampleIndex++] = latency;
                    } else if (target.timestampNanos() != 0) {
                        invalid++;
                    }
                }
                if (allocations != null) counters[5] = allocatedDelta(allocations, id, before);
                counters[0] = messages;
                counters[1] = invalid;
                counters[3] = empty;
                if (sampleIndex != samples.length) throw new IllegalStateException("Wrong sample count");
            } catch (Throwable error) { errors[1] = error; }
            finally { ready.countDown(); }
        });
        long gcBefore = gcCollections();
        producer.start();
        consumer.start();
        try {
            if (!ready.await(10, java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException("Startup timeout");
            long begin = System.nanoTime();
            start.countDown();
            long deadline = begin + Duration.ofSeconds(60).toNanos();
            if (!joinUntil(producer, deadline) || !joinUntil(consumer, deadline)) throw new IllegalStateException("Transfer timeout");
            long duration = System.nanoTime() - begin;
            long gc = gcCollections() - gcBefore;
            for (Throwable error : errors) if (error != null) throw new IllegalStateException("Actor failed", error);
            if (counters[0] != messages || counters[1] != 0 || buffer.poll(target)) {
                throw new IllegalStateException("Count, FIFO, payload or timestamp invariant violated: " + Arrays.toString(counters));
            }
            Arrays.sort(samples); // All statistics and sorting are outside the transfer loop.
            return new Result(samples.length, counters[1], percentileSorted(samples, 50, 100), percentileSorted(samples, 90, 100),
                    percentileSorted(samples, 99, 100), percentileSorted(samples, 999, 1000), percentileSorted(samples, 9999, 10000),
                    samples[samples.length - 1], duration, counters[2], counters[3], counters[4], counters[5], gc);
        } finally {
            start.countDown();
            producer.interrupt();
            consumer.interrupt();
            // Daemon actors plus bounded joins ensure even a broken protocol cannot keep the JVM alive.
            producer.join(100);
            consumer.join(100);
        }
    }

    static long percentileSorted(long[] sorted, int numerator, int denominator) {
        if (sorted.length == 0 || numerator <= 0 || denominator <= 0 || numerator > denominator) {
            throw new IllegalArgumentException("Nonempty sorted samples and percentile in (0,1] required");
        }
        int index = (int) (((long) sorted.length * numerator + denominator - 1) / denominator - 1);
        return sorted[index];
    }

    private static boolean joinUntil(Thread thread, long deadline) throws InterruptedException {
        long remaining = deadline - System.nanoTime();
        return remaining > 0 ? thread.join(Duration.ofNanos(remaining)) : !thread.isAlive();
    }

    private static ThreadMXBean allocationBean() {
        if (ManagementFactory.getThreadMXBean() instanceof ThreadMXBean bean && bean.isThreadAllocatedMemorySupported()) {
            if (!bean.isThreadAllocatedMemoryEnabled()) bean.setThreadAllocatedMemoryEnabled(true);
            return bean;
        }
        throw new IllegalStateException("Allocation measurement unavailable");
    }

    private static long allocatedDelta(ThreadMXBean bean, long id, long before) {
        long after = bean.getThreadAllocatedBytes(id);
        return before < 0 || after < before ? -1 : after - before;
    }

    private static long gcCollections() {
        return ManagementFactory.getGarbageCollectorMXBeans().stream()
                .mapToLong(b -> Math.max(0, b.getCollectionCount())).sum();
    }

    private static void pin(String role) throws Exception {
        String cpu = System.getProperty("spsc." + role + "Cpu");
        if (cpu != null) {
            Object observed = Class.forName("org.hft.experiments.spsc.WindowsThreadAffinity")
                    .getMethod("pin", int.class).invoke(null, Integer.parseInt(cpu));
            System.out.println("Affinity " + role + ": requested=" + cpu + ", observed=" + observed);
        }
    }
}
