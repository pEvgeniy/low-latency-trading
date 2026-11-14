package org.hft.experiments.mpsccontention;

import com.sun.management.ThreadMXBean;
import org.hft.concurrent.MpscRingBuffer;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.hft.concurrent.MpscRingBuffer.PollResult.*;

/** Fixed-work validated component throughput of an instrumented baseline, not queue latency. */
public final class MpscContentionExperiment {
    static final int MESSAGES = 10_000_000;
    static final int WARMUPS = 5;
    static final int MEASUREMENTS = 10;
    private static final ThreadMXBean ALLOCATIONS = allocationCounter();

    private MpscContentionExperiment() { }

    record Trial(long elapsedNanos, long failedCas, long full, long pending, long empty,
                 int consumed, long[] allocatedBytes) {
        double millionMessagesPerSecond() { return consumed * 1_000.0 / elapsedNanos; }
    }

    static Trial run(int producers, int messages) throws InterruptedException {
        if (producers <= 0 || messages <= 0 || messages % producers != 0) {
            throw new IllegalArgumentException("positive producers must divide positive messages");
        }
        int perProducer = messages / producers;
        var buffer = new MpscRingBuffer(1024);
        var target = new MpscRingBuffer.Message();
        boolean[] seen = new boolean[messages];
        int[] next = new int[producers];
        var failure = new AtomicReference<Throwable>();
        var ready = new CountDownLatch(producers + 1);
        var start = new CountDownLatch(1);
        Thread[] workers = new Thread[producers + 1];
        long[] begin = new long[workers.length];
        long[] end = new long[workers.length];
        long[] allocated = new long[workers.length];
        long[] failedCas = new long[producers];
        long[] full = new long[producers];
        long[] consumerCounts = new long[2];
        for (int p = 0; p < producers; p++) {
            int id = p;
            workers[p] = worker("mpsc-producer-" + p, failure, () -> {
                primeCounterAndAwait(ready, start);
                long bytesBefore = ALLOCATIONS.getCurrentThreadAllocatedBytes();
                long started = System.nanoTime();
                long localCas = 0, localFull = 0, attempts = 0;
                for (int sequence = 0; sequence < perProducer; sequence++) {
                    long bid = ((long) id << 32) | sequence;
                    for (;;) {
                        if ((attempts++ & 4095) == 0) checkRunning(failure);
                        long result = buffer.offerCounted(bid, bid + 1);
                        if (result >= 0) {
                            localCas += result;
                            break;
                        }
                        localCas += -result - 1; // Include CAS failures before a FULL return.
                        localFull++;
                        Thread.onSpinWait();
                    }
                }
                long finished = System.nanoTime();
                long bytesAfter = ALLOCATIONS.getCurrentThreadAllocatedBytes();
                // Each worker writes shared result arrays once, after its measured loop.
                begin[id] = started;
                end[id] = finished;
                allocated[id] = bytesAfter - bytesBefore;
                failedCas[id] = localCas;
                full[id] = localFull;
            });
        }
        workers[producers] = worker("mpsc-consumer", failure, () -> {
            primeCounterAndAwait(ready, start);
            long bytesBefore = ALLOCATIONS.getCurrentThreadAllocatedBytes();
            long started = System.nanoTime();
            long localPending = 0, localEmpty = 0, attempts = 0;
            for (int received = 0; received < messages;) {
                if ((attempts++ & 4095) == 0) checkRunning(failure);
                var result = buffer.poll(target);
                if (result != SUCCESS) {
                    if (result == PENDING) localPending++;
                    else localEmpty++;
                    Thread.onSpinWait();
                    continue;
                }
                long bid = target.bid();
                int producer = (int) (bid >>> 32);
                long sequence = bid & 0xffff_ffffL;
                if (producer < 0 || producer >= producers || sequence >= perProducer
                        || target.ask() != bid + 1) {
                    throw new IllegalStateException("invalid payload: " + bid + "/" + target.ask());
                }
                int index = producer * perProducer + (int) sequence;
                if (seen[index]) throw new IllegalStateException("duplicate message: " + bid);
                if (sequence != next[producer]) throw new IllegalStateException("producer order: " + bid);
                seen[index] = true;
                next[producer]++;
                received++;
            }
            long finished = System.nanoTime();
            long bytesAfter = ALLOCATIONS.getCurrentThreadAllocatedBytes();
            begin[producers] = started;
            end[producers] = finished;
            allocated[producers] = bytesAfter - bytesBefore;
            consumerCounts[0] = localPending;
            consumerCounts[1] = localEmpty;
        });
        for (Thread worker : workers) worker.start();
        try {
            if (!ready.await(30, TimeUnit.SECONDS)) throw new IllegalStateException("ready timeout");
            start.countDown();
            long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
            for (Thread worker : workers) {
                long remaining = deadline - System.nanoTime();
                if (worker.isAlive() && (remaining <= 0 || !worker.join(Duration.ofNanos(remaining)))) {
                    throw new IllegalStateException("trial timeout: " + worker.getName());
                }
            }
            if (failure.get() != null) throw new IllegalStateException("worker failure", failure.get());
            for (int count : next) if (count != perProducer) throw new IllegalStateException("missing messages");
            for (boolean present : seen) if (!present) throw new IllegalStateException("missing message");
            if (buffer.poll(target) != EMPTY) throw new IllegalStateException("queue not drained");
            long cas = Arrays.stream(failedCas).sum();
            if (producers == 1 && cas != 0) throw new IllegalStateException("strong CAS failed with 1P");
            for (long bytes : allocated) if (bytes < 0) throw new IllegalStateException("allocation counter unavailable");
            long elapsed = Arrays.stream(end).max().orElseThrow() - Arrays.stream(begin).min().orElseThrow();
            return new Trial(elapsed, cas, Arrays.stream(full).sum(), consumerCounts[0], consumerCounts[1],
                    messages, allocated);
        } finally {
            start.countDown();
            for (Thread worker : workers) worker.interrupt();
            for (Thread worker : workers) worker.join(1000);
            for (Thread worker : workers) if (worker.isAlive()) throw new IllegalStateException("worker did not stop");
        }
    }

    private static void primeCounterAndAwait(CountDownLatch ready, CountDownLatch start) throws InterruptedException {
        ALLOCATIONS.getCurrentThreadAllocatedBytes();
        ALLOCATIONS.getCurrentThreadAllocatedBytes();
        ready.countDown();
        if (!start.await(30, TimeUnit.SECONDS)) throw new IllegalStateException("start timeout");
    }

    private static Thread worker(String name, AtomicReference<Throwable> failure, Worker body) {
        return Thread.ofPlatform().name(name).daemon().unstarted(() -> {
            try { body.run(); }
            catch (Throwable error) { failure.compareAndSet(null, error); }
        });
    }

    @FunctionalInterface
    private interface Worker { void run() throws Exception; }

    private static void checkRunning(AtomicReference<Throwable> failure) {
        if (Thread.currentThread().isInterrupted() || failure.get() != null) {
            throw new IllegalStateException("worker cancelled", failure.get());
        }
    }

    private static ThreadMXBean allocationCounter() {
        if (!(ManagementFactory.getThreadMXBean() instanceof ThreadMXBean bean)
                || !bean.isThreadAllocatedMemorySupported()) {
            throw new IllegalStateException("ThreadMXBean allocation support required");
        }
        if (!bean.isThreadAllocatedMemoryEnabled()) bean.setThreadAllocatedMemoryEnabled(true);
        return bean;
    }

    private static String environment() {
        return "java=" + System.getProperty("java.runtime.version")
                + "\nvendor=" + System.getProperty("java.vendor")
                + "\nos=" + System.getProperty("os.name") + " " + System.getProperty("os.version")
                + "\narch=" + System.getProperty("os.arch")
                + "\nprocessors=" + Runtime.getRuntime().availableProcessors()
                + "\nprocessorIdentifier=" + System.getenv("PROCESSOR_IDENTIFIER")
                + "\njvmArgs=" + ManagementFactory.getRuntimeMXBean().getInputArguments()
                + "\ngc=" + ManagementFactory.getGarbageCollectorMXBeans().stream().map(b -> b.getName()).toList()
                + "\nheapMaxBytes=" + Runtime.getRuntime().maxMemory() + "\n";
    }

    private static void fork(int producers, Path output) throws Exception {
        Files.writeString(Path.of(output + ".environment.txt"), environment());
        // Untimed correctness preflight, followed by exactly 5 full-size warmups.
        run(producers, 100_000);
        StringBuilder csv = new StringBuilder("phase,iteration,producers,messages,elapsedNanos,millionMsgPerSecond,"
                + "failedCas,full,pending,empty,lost,duplicates,orderingViolations,allocatedBytesByWorker\n");
        for (int i = 0; i < WARMUPS + MEASUREMENTS; i++) {
            Trial trial = run(producers, MESSAGES);
            boolean measured = i >= WARMUPS;
            if (measured) for (long bytes : trial.allocatedBytes()) {
                if (bytes != 0) throw new IllegalStateException("measured hot-path allocations: " + Arrays.toString(trial.allocatedBytes()));
            }
            String phase = measured ? "measurement" : "warmup";
            int iteration = measured ? i - WARMUPS + 1 : i + 1;
            String allocationText = Arrays.toString(trial.allocatedBytes()).replace(", ", ";");
            csv.append(phase).append(',').append(iteration).append(',').append(producers).append(',')
                    .append(MESSAGES).append(',').append(trial.elapsedNanos()).append(',')
                    .append(trial.millionMessagesPerSecond()).append(',').append(trial.failedCas()).append(',')
                    .append(trial.full()).append(',').append(trial.pending()).append(',').append(trial.empty())
                    .append(",0,0,0,").append(allocationText).append('\n');
            Files.writeString(output, csv); // Outside timing; partial CSV never produces a suite summary.
            System.out.printf(Locale.ROOT, "%dP %s %d: %.3f M msg/s, CAS=%d FULL=%d PENDING=%d allocations=%s%n",
                    producers, phase, iteration, trial.millionMessagesPerSecond(), trial.failedCas(), trial.full(),
                    trial.pending(), allocationText);
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 3 && args[0].equals("worker")) {
            int producers = Integer.parseInt(args[1]);
            if (producers != 1 && producers != 2 && producers != 4 && producers != 8) {
                throw new IllegalArgumentException("producers must be 1/2/4/8");
            }
            fork(producers, Path.of(args[2]));
            return;
        }
        if (args.length > 1) throw new IllegalArgumentException("Usage: [new output directory]");
        Path output = Path.of(args.length == 1 ? args[0] : "build/reports/mpsc-contention").toAbsolutePath();
        Files.createDirectory(output); // Never overwrite a prior suite.
        Files.writeString(output.resolve("environment.txt"), environment());
        List<Integer> order = new ArrayList<>(List.of(1, 2, 4, 8));
        Collections.shuffle(order, new Random(20261024));
        Files.writeString(output.resolve("execution-order.txt"), order.toString() + "\n");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        for (int producers : order) {
            String stem = "p" + producers;
            Process process = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                    MpscContentionExperiment.class.getName(), "worker", Integer.toString(producers),
                    output.resolve(stem + ".csv").toString())
                    .redirectErrorStream(true).redirectOutput(output.resolve(stem + ".log").toFile()).start();
            try {
                if (!process.waitFor(600, TimeUnit.SECONDS)) throw new IllegalStateException("fork timeout: " + stem);
                if (process.exitValue() != 0) throw new IllegalStateException("fork failed, see " + output.resolve(stem + ".log"));
            } finally {
                if (process.isAlive()) process.destroyForcibly().waitFor();
            }
            System.out.println("Completed " + producers + "P (5 warmups + 10 measurements)");
        }
        StringBuilder summary = new StringBuilder("LLT-007.2 — MPSC Contention\n\n"
                + "Capacity: 1024\nConsumer: 1\nMessages per trial: 10_000_000\n"
                + "One independent JVM per configuration; 5 warmups + 10 measurements\n"
                + "Throughput: median of 10 measured trials [min, max], M msg/s\n"
                + "Counters: totals over 10 measured trials (100_000_000 messages per configuration)\n\n");
        for (int producers : new int[]{1, 2, 4, 8}) {
            double[] rates = new double[MEASUREMENTS];
            int count = 0;
            long cas = 0, full = 0, pending = 0, empty = 0;
            for (String row : Files.readAllLines(output.resolve("p" + producers + ".csv"))) {
                if (!row.startsWith("measurement,")) continue;
                String[] fields = row.split(",");
                rates[count++] = Double.parseDouble(fields[5]);
                cas += Long.parseLong(fields[6]);
                full += Long.parseLong(fields[7]);
                pending += Long.parseLong(fields[8]);
                empty += Long.parseLong(fields[9]);
            }
            if (count != MEASUREMENTS) throw new IllegalStateException("incomplete measurements");
            Arrays.sort(rates);
            double median = (rates[4] + rates[5]) / 2;
            summary.append(String.format(Locale.ROOT,
                    "%dP: %.3f [%.3f, %.3f] M msg/s; Failed CAS=%d; FULL=%d; PENDING=%d; EMPTY=%d%n",
                    producers, median, rates[0], rates[9], cas, full, pending, empty));
        }
        summary.append("\nLost messages: 0\nDuplicate messages: 0\nOrdering violations: 0\n"
                + "Measured hot-path allocated bytes: 0 on every worker in every measured trial\n");
        Files.writeString(output.resolve("results.txt"), summary);
        System.out.print(summary);
    }
}
