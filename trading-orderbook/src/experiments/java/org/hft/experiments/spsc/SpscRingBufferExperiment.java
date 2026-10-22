package org.hft.experiments.spsc;

import com.sun.management.ThreadMXBean;
import org.hft.concurrent.SpscRingBuffer;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Fixed-count component throughput with payload validation, not a per-message latency benchmark. */
public final class SpscRingBufferExperiment {
    private static final String HEADER = "phase,iteration,processed,invalid,nanos,producerAllocatedBytes,consumerAllocatedBytes\n";

    private record Trial(long processed, long invalid, long nanos, long producerBytes, long consumerBytes) {
        String csv(String phase, int iteration) {
            return phase + "," + iteration + "," + processed + "," + invalid + "," + nanos
                    + "," + producerBytes + "," + consumerBytes + "\n";
        }
    }

    private SpscRingBufferExperiment() { }

    public static void main(String[] args) throws Exception {
        if (args.length == 6 && args[0].equals("--worker")) {
            worker(args[1], positive(args[2]), positive(args[3]), positive(args[4]), Path.of(args[5]));
            return;
        }
        if (args.length != 0 && args.length != 7) {
            throw new IllegalArgumentException("Usage: [all|verify messages forks warmups measurements timeoutMs outputDir]");
        }
        String mode = args.length == 0 ? "all" : args[0];
        if (!mode.equals("all") && !mode.equals("verify")) throw new IllegalArgumentException("Expected all or verify");
        int messages = args.length == 0 ? 10_000_000 : positive(args[1]);
        int forks = args.length == 0 ? 3 : positive(args[2]);
        int warmups = args.length == 0 ? 3 : positive(args[3]);
        int measurements = args.length == 0 ? 5 : positive(args[4]);
        int timeout = args.length == 0 ? 180_000 : positive(args[5]);
        Path output = Path.of(args.length == 0 ? "build/reports/spsc-ring-buffer" : args[6]).toAbsolutePath();
        Files.createDirectories(output);
        Files.deleteIfExists(output.resolve("results.txt"));
        Files.writeString(output.resolve("environment.txt"), environment()
                + "\nmessages=" + messages + "\ncapacity=1024\nforks=" + forks
                + "\nwarmups=" + warmups + "\nmeasurements=" + measurements + "\ntimeoutMillis=" + timeout + "\n");

        runIsolated("correctness", messages, warmups, measurements, timeout, output.resolve("correctness.csv"));
        System.out.println("Correctness: " + messages + " messages, Invalid: 0");
        if (mode.equals("verify")) return;

        List<Double> rates = new ArrayList<>();
        StringBuilder report = new StringBuilder("LLT-005.1 — SPSC Ring Buffer\n\nCapacity: 1024\nMessages per trial: ")
                .append(messages).append("\nWarmups per fork: ").append(warmups)
                .append("\nMeasurements per fork: ").append(measurements).append('\n');
        for (int fork = 1; fork <= forks; fork++) {
            Path csv = output.resolve("fork-" + fork + ".csv");
            runIsolated("throughput", messages, warmups, measurements, timeout, csv);
            report.append("\nFork ").append(fork).append(":\n");
            int measured = 0;
            int warmed = 0;
            int allocationTrials = 0;
            List<String> lines = Files.readAllLines(csv);
            for (String line : lines.subList(1, lines.size())) {
                String[] fields = line.split(",");
                if (Long.parseLong(fields[2]) != messages || Long.parseLong(fields[3]) != 0) {
                    throw new IllegalStateException("Invalid trial: " + line);
                }
                switch (fields[0]) {
                    case "warmup" -> warmed++;
                    case "allocation" -> {
                        allocationTrials++;
                        report.append("  Transfer allocations (producer/consumer bytes): ")
                                .append(fields[5]).append('/').append(fields[6]).append('\n');
                    }
                    case "measurement" -> {
                        long nanos = Long.parseLong(fields[4]);
                        if (nanos <= 0) throw new IllegalStateException("Non-positive trial duration");
                        double rate = messages * 1_000_000_000.0 / nanos;
                        rates.add(rate);
                        measured++;
                        report.append(String.format(Locale.ROOT, "  Trial %d: %.3f ms, %.3f M messages/s, Invalid: 0%n",
                                measured, nanos / 1_000_000.0, rate / 1_000_000.0));
                    }
                    default -> throw new IllegalStateException("Unexpected row: " + line);
                }
            }
            if (warmed != warmups || measured != measurements || allocationTrials != 1) {
                throw new IllegalStateException("Incomplete fork results");
            }
            System.out.println("Fork " + fork + " completed: " + measured + " valid measured trials");
        }
        double[] sorted = rates.stream().mapToDouble(Double::doubleValue).sorted().toArray();
        int middle = sorted.length / 2;
        double median = sorted.length % 2 == 0 ? (sorted[middle - 1] + sorted[middle]) / 2 : sorted[middle];
        report.append(String.format(Locale.ROOT,
                "\nThroughput min/median/max: %.3f / %.3f / %.3f M messages/s%n",
                sorted[0] / 1_000_000, median / 1_000_000, sorted[sorted.length - 1] / 1_000_000));
        Files.writeString(output.resolve("results.txt"), report);
        System.out.print(report);
    }

    private static void runIsolated(String mode, int messages, int warmups, int measurements,
                                    int timeout, Path csv) throws Exception {
        Files.deleteIfExists(csv);
        Path log = csv.resolveSibling(csv.getFileName() + ".log");
        List<String> command = new ArrayList<>();
        command.add(javaExecutable());
        // JavaExec flags are not automatically inherited by ProcessBuilder children.
        if (Boolean.getBoolean("spsc.contended")) {
            command.add("--add-exports=java.base/jdk.internal.vm.annotation=ALL-UNNAMED");
            command.add("-XX:-RestrictContended");
            command.add("-Dspsc.contended=true");
        }
        command.addAll(List.of("-cp", System.getProperty("java.class.path"),
                SpscRingBufferExperiment.class.getName(), "--worker", mode, Integer.toString(messages),
                Integer.toString(warmups), Integer.toString(measurements), csv.toString()));
        Process process = new ProcessBuilder(command)
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        boolean completed;
        try {
            completed = process.waitFor(timeout, TimeUnit.MILLISECONDS);
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                if (!process.waitFor(5, TimeUnit.SECONDS)) throw new IllegalStateException("Worker could not be terminated");
            }
        }
        if (!completed) throw new IllegalStateException("Worker timeout: " + mode + "; see " + log);
        if (process.exitValue() != 0) throw new IllegalStateException("Worker failed; see " + log);
        if (!Files.exists(csv)) throw new IllegalStateException("Worker produced no result");
    }

    private static void worker(String mode, int messages, int warmups, int measurements, Path csv) throws Exception {
        Files.writeString(csv.resolveSibling(csv.getFileName() + ".environment.txt"), environment());
        StringBuilder rows = new StringBuilder(HEADER);
        if (mode.equals("correctness")) {
            rows.append(transfer(messages, false, null).csv("correctness", 1));
        } else if (mode.equals("throughput")) {
            for (int i = 1; i <= warmups; i++) rows.append(transfer(messages, false, null).csv("warmup", i));
            // Allocation diagnostics are separate from timed trials, after warmup in this JVM.
            ThreadMXBean allocations = allocationBean();
            Trial allocation = transfer(messages, false, allocations);
            rows.append(allocation.csv("allocation", 1));
            if (allocation.producerBytes > 0 || allocation.consumerBytes > 0) {
                Files.writeString(csv, rows);
                throw new IllegalStateException("Transfer loop allocated; investigate before timing");
            }
            for (int i = 1; i <= measurements; i++) rows.append(transfer(messages, true, null).csv("measurement", i));
        } else {
            throw new IllegalArgumentException("Unknown worker mode");
        }
        Files.writeString(csv, rows);
    }

    private static Trial transfer(int messages, boolean timed, ThreadMXBean allocations) throws Exception {
        SpscRingBuffer buffer = new SpscRingBuffer();
        SpscRingBuffer.Message target = new SpscRingBuffer.Message();
        buffer.offer(10, 11); // Resolve both VarHandle access paths before the actual transfer.
        buffer.poll(target);
        long[] results = {0, 0, -1, -1}; // Processed, invalid, producer bytes, consumer bytes.
        Throwable[] errors = new Throwable[2];
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        Thread producer = Thread.ofPlatform().name("spsc-producer").unstarted(() -> {
            try {
                pinConfiguredThread("producer");
                long id = Thread.currentThread().threadId();
                if (allocations != null) allocations.getThreadAllocatedBytes(id); // Resolve counter access.
                ready.countDown();
                start.await();
                long before = allocations == null ? -1 : allocations.getThreadAllocatedBytes(id);
                for (long sequence = 1; sequence <= messages; sequence++) {
                    long bid = sequence * 10;
                    while (!buffer.offer(bid, bid + 1)) Thread.onSpinWait();
                }
                if (allocations != null) results[2] = allocatedDelta(allocations, id, before);
            } catch (Throwable error) {
                errors[0] = error;
                error.printStackTrace();
            } finally {
                ready.countDown();
            }
        });
        Thread consumer = Thread.ofPlatform().name("spsc-consumer").unstarted(() -> {
            try {
                pinConfiguredThread("consumer");
                long id = Thread.currentThread().threadId();
                if (allocations != null) allocations.getThreadAllocatedBytes(id);
                ready.countDown();
                start.await();
                long before = allocations == null ? -1 : allocations.getThreadAllocatedBytes(id);
                long invalid = 0;
                for (long sequence = 1; sequence <= messages; sequence++) {
                    while (!buffer.poll(target)) Thread.onSpinWait();
                    long bid = target.bid();
                    long ask = target.ask();
                    if (bid != sequence * 10 || ask != bid + 1) invalid++;
                }
                if (allocations != null) results[3] = allocatedDelta(allocations, id, before);
                results[0] = messages;
                results[1] = invalid;
            } catch (Throwable error) {
                errors[1] = error;
                error.printStackTrace();
            } finally {
                ready.countDown();
            }
        });
        producer.start();
        consumer.start();
        ready.await();
        long begin = timed ? System.nanoTime() : 0;
        start.countDown();
        producer.join(); // An external supervisor bounds this entire worker JVM.
        consumer.join();
        long nanos = timed ? System.nanoTime() - begin : 0;
        for (Throwable error : errors) if (error != null) throw new IllegalStateException("Actor failed", error);
        if (results[0] != messages || results[1] != 0 || buffer.poll(target)) {
            throw new IllegalStateException("Payload/order/count invariant violated: " + Arrays.toString(results));
        }
        return new Trial(results[0], results[1], nanos, results[2], results[3]);
    }

    private static long allocatedDelta(ThreadMXBean bean, long id, long before) {
        long after = bean.getThreadAllocatedBytes(id);
        return before < 0 || after < before ? -1 : after - before;
    }

    private static void pinConfiguredThread(String role) throws Exception {
        String cpu = System.getProperty("spsc." + role + "Cpu");
        if (cpu == null) return;
        // The optional preview/native helper is loaded only for affinity experiments.
        Object observed = Class.forName("org.hft.experiments.spsc.WindowsThreadAffinity")
                .getMethod("pin", int.class).invoke(null, Integer.parseInt(cpu));
        System.out.println("Affinity " + role + ": requested=" + cpu + ", observed=" + observed);
    }

    private static ThreadMXBean allocationBean() {
        if (ManagementFactory.getThreadMXBean() instanceof ThreadMXBean bean && bean.isThreadAllocatedMemorySupported()) {
            if (!bean.isThreadAllocatedMemoryEnabled()) bean.setThreadAllocatedMemoryEnabled(true);
            return bean;
        }
        return null;
    }

    private static String environment() {
        return "java.runtime.version=" + System.getProperty("java.runtime.version")
                + "\njava.vendor=" + System.getProperty("java.vendor")
                + "\nos=" + System.getProperty("os.name") + " " + System.getProperty("os.version")
                + "\narch=" + System.getProperty("os.arch")
                + "\navailableProcessors=" + Runtime.getRuntime().availableProcessors()
                + "\njvmArgs=" + ManagementFactory.getRuntimeMXBean().getInputArguments() + "\n";
    }

    private static int positive(String value) {
        int parsed = Integer.parseInt(value);
        if (parsed <= 0) throw new IllegalArgumentException("Expected positive integer: " + value);
        return parsed;
    }

    private static String javaExecutable() {
        return Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
    }
}
