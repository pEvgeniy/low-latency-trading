package org.hft.experiments.cascontention;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Fixed-work component throughput, with independent JVM forks and post-join validation. */
public final class CasContentionExperiment {
    static final int INCREMENTS = 2_000_000;
    static final int WARMUPS = 3;
    static final int MEASUREMENTS = 5;
    static final int FORKS = 3;
    private static final String[] VARIANTS = {"CasCounter", "AtomicCounter", "AdderCounter"};
    private static final int[] THREADS = {1, 2, 4, 8};

    private CasContentionExperiment() { }

    record Trial(long elapsedNanos, long failedCas, long finalValue) {
        double throughput() { return finalValue * 1_000_000_000.0 / elapsedNanos; }
    }

    static Counter counter(String variant) {
        return switch (variant) {
            case "CasCounter" -> new CasCounter();
            case "AtomicCounter" -> new AtomicCounter();
            case "AdderCounter" -> new AdderCounter();
            default -> throw new IllegalArgumentException("Unknown counter: " + variant);
        };
    }

    static Trial run(Counter counter, int threads, int increments) throws InterruptedException {
        if (threads <= 0 || increments <= 0) {
            throw new IllegalArgumentException("threads and increments must be positive");
        }
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        long[] retries = new long[threads];
        Thread[] workers = new Thread[threads];
        for (int t = 0; t < threads; t++) {
            int index = t;
            workers[t] = new Thread(() -> {
                ready.countDown();
                try {
                    start.await();
                    long localRetries = 0;
                    for (int i = 0; i < increments; i++) {
                        localRetries += counter.increment();
                    }
                    retries[index] = localRetries; // One write per worker, outside the hot loop.
                } catch (Throwable e) {
                    failure.compareAndSet(null, e);
                } finally {
                    done.countDown();
                }
            }, "counter-" + t);
            workers[t].setDaemon(true); // Parent also enforces a whole-process timeout.
        }
        for (Thread worker : workers) worker.start();
        if (!ready.await(30, TimeUnit.SECONDS)) {
            start.countDown();
            throw new IllegalStateException("Workers did not become ready");
        }
        long before = System.nanoTime();
        start.countDown();
        boolean completed = done.await(60, TimeUnit.SECONDS);
        long elapsed = System.nanoTime() - before;
        if (!completed) throw new IllegalStateException("Counter trial timed out");
        for (Thread worker : workers) worker.join();
        if (failure.get() != null) throw new IllegalStateException("Worker failed", failure.get());
        long expected = (long) threads * increments;
        long actual = counter.value();
        if (actual != expected) {
            throw new IllegalStateException("Expected " + expected + ", got " + actual);
        }
        long failedCas = Arrays.stream(retries).sum();
        if (threads == 1 && failedCas != 0) {
            throw new IllegalStateException("Uncontended strong CAS must not fail");
        }
        return new Trial(elapsed, failedCas, actual);
    }

    private static void worker(String variant, int threads, Path output) throws Exception {
        StringBuilder csv = new StringBuilder("phase,iteration,elapsedNanos,throughputOpsPerSecond,failedCas,finalValue\n");
        for (int i = 0; i < WARMUPS + MEASUREMENTS; i++) {
            // Fresh zero counter every trial, including fresh LongAdder cells.
            Trial trial = run(counter(variant), threads, INCREMENTS);
            csv.append(i < WARMUPS ? "warmup" : "measurement").append(',')
                    .append(i < WARMUPS ? i + 1 : i - WARMUPS + 1).append(',')
                    .append(trial.elapsedNanos()).append(',').append(trial.throughput()).append(',')
                    .append(trial.failedCas()).append(',').append(trial.finalValue()).append('\n');
        }
        Files.writeString(output, csv);
        Files.writeString(Path.of(output + ".environment.txt"), environment());
    }

    private static String environment() {
        return "java=" + System.getProperty("java.runtime.version")
                + "\nvendor=" + System.getProperty("java.vendor")
                + "\nos=" + System.getProperty("os.name") + " " + System.getProperty("os.version")
                + "\narch=" + System.getProperty("os.arch")
                + "\nprocessors=" + Runtime.getRuntime().availableProcessors()
                + "\nprocessorIdentifier=" + System.getenv("PROCESSOR_IDENTIFIER")
                + "\njvmArgs=" + ManagementFactory.getRuntimeMXBean().getInputArguments()
                + "\ngc=" + ManagementFactory.getGarbageCollectorMXBeans().stream()
                        .map(bean -> bean.getName()).toList() + "\n";
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 4 && args[0].equals("worker")) {
            worker(args[1], Integer.parseInt(args[2]), Path.of(args[3]));
            return;
        }
        if (args.length > 1) throw new IllegalArgumentException("Usage: [output directory]");
        Path output = Path.of(args.length == 1 ? args[0] : "build/reports/cas-contention").toAbsolutePath();
        // A fresh directory prevents stale results from being mistaken for a completed suite.
        Files.createDirectory(output);
        Files.writeString(output.resolve("environment.txt"), environment());
        record Job(String variant, int threads, int fork) { }
        List<Job> jobs = new ArrayList<>();
        for (String variant : VARIANTS) {
            for (int threads : THREADS) {
                for (int fork = 1; fork <= FORKS; fork++) jobs.add(new Job(variant, threads, fork));
            }
        }
        Collections.shuffle(jobs, new Random(20261022));
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        for (Job job : jobs) {
            String stem = job.variant() + "-t" + job.threads() + "-f" + job.fork();
            Process process = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                    CasContentionExperiment.class.getName(), "worker", job.variant(),
                    Integer.toString(job.threads()), output.resolve(stem + ".csv").toString())
                    .redirectErrorStream(true).redirectOutput(output.resolve(stem + ".log").toFile()).start();
            try {
                if (!process.waitFor(180, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Worker timeout: " + stem);
                }
                if (process.exitValue() != 0) throw new IllegalStateException("Worker failed: " + stem);
            } finally {
                if (process.isAlive()) process.destroyForcibly().waitFor();
            }
            System.out.println("Completed " + stem);
        }
        StringBuilder yaml = new StringBuilder("Experiment: LLT-006.1 — CAS Contention\n"
                + "Threads: [1, 2, 4, 8]\nThroughput unit: ops/s\n"
                + "Aggregation: median of 3 fork medians, 5 measurements per fork\n"
                + "Failed CAS aggregation: total over 15 measured trials per thread count\n");
        for (String variant : VARIANTS) {
            List<String> rates = new ArrayList<>();
            List<String> ranges = new ArrayList<>();
            List<String> failures = new ArrayList<>();
            List<String> values = new ArrayList<>();
            for (int threads : THREADS) {
                double[] forkRates = new double[FORKS];
                long failedCas = 0;
                for (int fork = 1; fork <= FORKS; fork++) {
                    List<String> rows = Files.readAllLines(output.resolve(variant + "-t" + threads + "-f" + fork + ".csv"));
                    double[] trialRates = new double[MEASUREMENTS];
                    int n = 0;
                    for (String row : rows) {
                        if (!row.startsWith("measurement,")) continue;
                        String[] fields = row.split(",");
                        trialRates[n++] = Double.parseDouble(fields[3]);
                        failedCas += Long.parseLong(fields[4]);
                    }
                    if (n != MEASUREMENTS) throw new IllegalStateException("Incomplete fork");
                    Arrays.sort(trialRates);
                    forkRates[fork - 1] = trialRates[MEASUREMENTS / 2];
                }
                Arrays.sort(forkRates);
                rates.add(String.format(Locale.ROOT, "%.0f", forkRates[FORKS / 2]));
                ranges.add(String.format(Locale.ROOT, "[%.0f, %.0f]", forkRates[0], forkRates[FORKS - 1]));
                failures.add(Long.toString(failedCas));
                values.add(Long.toString((long) threads * INCREMENTS));
            }
            yaml.append(variant).append(":\n  Throughput: [").append(String.join(", ", rates)).append("]\n")
                    .append("  Fork median min-max: [").append(String.join(", ", ranges)).append("]\n");
            if (variant.equals("CasCounter")) {
                yaml.append("  Failed CAS: [").append(String.join(", ", failures)).append("]\n");
            }
            yaml.append("  Final value: [").append(String.join(", ", values)).append("]\n");
        }
        Files.writeString(output.resolve("results.yaml"), yaml);
        System.out.print(yaml);
    }
}
