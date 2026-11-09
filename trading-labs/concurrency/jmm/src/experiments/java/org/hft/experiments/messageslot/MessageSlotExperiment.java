package org.hft.experiments.messageslot;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** LLT-004.4: observations of a reusable SPSC slot, not a latency benchmark. */
public final class MessageSlotExperiment {
    private static final VarHandle PUBLISHED;
    private static final VarHandle CONSUMED;

    static {
        try {
            PUBLISHED = MethodHandles.lookup().findVarHandle(MessageSlot.class, "published", long.class);
            CONSUMED = MethodHandles.lookup().findVarHandle(MessageSlot.class, "consumed", long.class);
        } catch (ReflectiveOperationException error) {
            throw new ExceptionInInitializerError(error);
        }
    }

    private enum Mode {
        PLAIN("Plain"), OPAQUE("Opaque"), RELEASE_ACQUIRE("Release/Acquire"), VOLATILE("Volatile");

        final String label;
        Mode(String label) { this.label = label; }

        long read(VarHandle handle, MessageSlot slot) {
            return switch (this) {
                case PLAIN -> (long) handle.get(slot);
                case OPAQUE -> (long) handle.getOpaque(slot);
                case RELEASE_ACQUIRE -> (long) handle.getAcquire(slot);
                case VOLATILE -> (long) handle.getVolatile(slot);
            };
        }

        void write(VarHandle handle, MessageSlot slot, long value) {
            switch (this) {
                case PLAIN -> handle.set(slot, value);
                case OPAQUE -> handle.setOpaque(slot, value);
                case RELEASE_ACQUIRE -> handle.setRelease(slot, value);
                case VOLATILE -> handle.setVolatile(slot, value);
            }
        }

        boolean guaranteesPublication() { return this == RELEASE_ACQUIRE || this == VOLATILE; }
    }

    private record Result(boolean timeout, long processed, long invalid, long nanos) {
        boolean valid(int iterations) { return !timeout && processed == iterations && invalid == 0; }

        String format(Mode mode, boolean timed) {
            return "\n" + mode.label + ":\n  Processed: " + (timeout ? "unknown" : processed)
                    + "\n  Invalid: " + (timeout ? "unknown" : invalid)
                    + (timed ? "\n  Duration: " + (timeout ? "unavailable"
                    : String.format(Locale.ROOT, "%.3f ms", nanos / 1_000_000.0)) : "")
                    + "\n  Status: " + (timeout ? "TIMEOUT" : "COMPLETED") + "\n";
        }
    }

    private MessageSlotExperiment() { }

    public static void main(String[] args) throws Exception {
        if (args.length == 5 && args[0].equals("--worker")) {
            runWorker(Mode.valueOf(args[1]), positiveInt(args[2]), Boolean.parseBoolean(args[3]),
                    Path.of(args[4]));
            return;
        }
        if (args.length > 3) throw new IllegalArgumentException("Usage: [iterations] [timeout ms] [output dir]");
        int iterations = args.length > 0 ? positiveInt(args[0]) : 1_000_000;
        int timeout = args.length > 1 ? positiveInt(args[1]) : 30_000;
        Path output = Path.of(args.length > 2 ? args[2] : "build/reports/message-slot").toAbsolutePath();
        Files.createDirectories(output);
        Files.deleteIfExists(output.resolve("results.txt"));
        Files.writeString(output.resolve("environment.txt"),
                "java.runtime.version=" + System.getProperty("java.runtime.version")
                        + "\njava.vendor=" + System.getProperty("java.vendor")
                        + "\nos=" + System.getProperty("os.name") + " " + System.getProperty("os.version")
                        + "\narch=" + System.getProperty("os.arch")
                        + "\navailableProcessors=" + Runtime.getRuntime().availableProcessors()
                        + "\niterations=" + iterations + "\nprocessTimeoutMillis=" + timeout + "\n");
        StringBuilder correctness = new StringBuilder("Correctness\nIterations: " + iterations + "\n");
        boolean failed = false;
        for (Mode mode : Mode.values()) {
            Result result = runIsolated(mode, iterations, timeout, false, output);
            correctness.append(result.format(mode, false));
            if (mode.guaranteesPublication() && !result.valid(iterations)) failed = true;
        }
        Files.writeString(output.resolve("correctness.txt"), correctness);
        System.out.print(correctness);
        if (failed) throw new IllegalStateException("Correctness failed for a guaranteed mode; timing skipped");

        StringBuilder report = new StringBuilder("LLT-004.4 — VarHandle Message Passing\n\nIterations: ")
                .append(iterations).append('\n');
        for (Mode mode : Mode.values()) {
            Result result = runIsolated(mode, iterations, timeout, true, output);
            report.append(result.format(mode, true));
            if (mode.guaranteesPublication() && !result.valid(iterations)) failed = true;
        }
        Files.writeString(output.resolve("results.txt"), report);
        System.out.print("\n" + report);
        if (failed) throw new IllegalStateException("Timed run failed for a guaranteed mode");
    }

    private static Result runIsolated(Mode mode, int iterations, int timeout, boolean timed, Path output)
            throws Exception {
        String prefix = mode.name().toLowerCase(Locale.ROOT) + (timed ? "-timed" : "-correctness");
        Path resultFile = output.resolve(prefix + ".txt");
        Files.deleteIfExists(resultFile);
        Process worker = new ProcessBuilder(javaExecutable(), "-cp", System.getProperty("java.class.path"),
                MessageSlotExperiment.class.getName(), "--worker", mode.name(), Integer.toString(iterations),
                Boolean.toString(timed), resultFile.toString())
                .redirectErrorStream(true).redirectOutput(output.resolve(prefix + ".log").toFile()).start();
        boolean completed;
        try {
            completed = worker.waitFor(timeout, TimeUnit.MILLISECONDS);
        } finally {
            if (worker.isAlive()) {
                worker.destroyForcibly();
                if (!worker.waitFor(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Could not terminate worker JVM");
                }
            }
        }
        if (!completed) return new Result(true, 0, 0, 0);
        if (worker.exitValue() != 0) throw new IllegalStateException("Worker failed; see " + prefix + ".log");
        String[] fields = Files.readString(resultFile).strip().split(" ");
        if (fields.length != 3) throw new IllegalStateException("Malformed worker result");
        Result result = new Result(false, Long.parseLong(fields[0]), Long.parseLong(fields[1]),
                Long.parseLong(fields[2]));
        if (result.processed != iterations || result.invalid < 0 || result.invalid > iterations || result.nanos < 0) {
            throw new IllegalStateException("Invalid worker counters");
        }
        return result;
    }

    private static void runWorker(Mode mode, int iterations, boolean timed, Path resultFile) throws Exception {
        MessageSlot slot = new MessageSlot(); // All four fields start at zero.
        // Resolve both access paths (including enum switch support) before the transfer loops.
        mode.write(PUBLISHED, slot, mode.read(PUBLISHED, slot));
        mode.write(CONSUMED, slot, mode.read(CONSUMED, slot));
        long[] counters = new long[2]; // Consumer-owned until join; no progress publication in the loop.
        Throwable[] failures = new Throwable[2]; // Each actor owns its element; coordinator reads after joins.
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        Thread producer = Thread.ofPlatform().name("slot-producer").unstarted(() -> {
            try {
                ready.countDown();
                start.await();
                for (long sequence = 1; sequence <= iterations; sequence++) {
                    while (mode.read(CONSUMED, slot) != sequence - 1) Thread.onSpinWait();
                    slot.bid = sequence * 10;
                    slot.ask = slot.bid + 1;
                    mode.write(PUBLISHED, slot, sequence);
                }
            } catch (Throwable error) {
                failures[0] = error;
            }
        });
        Thread consumer = Thread.ofPlatform().name("slot-consumer").unstarted(() -> {
            try {
                ready.countDown();
                start.await();
                long invalid = 0;
                for (long sequence = 1; sequence <= iterations; sequence++) {
                    while (mode.read(PUBLISHED, slot) != sequence) Thread.onSpinWait();
                    long bid = slot.bid;
                    long ask = slot.ask;
                    if (ask != bid + 1 || bid != sequence * 10 || ask != sequence * 10 + 1) invalid++;
                    mode.write(CONSUMED, slot, sequence); // Only after both reads and validation.
                }
                counters[0] = iterations;
                counters[1] = invalid;
            } catch (Throwable error) {
                failures[1] = error;
            }
        });
        producer.start();
        consumer.start();
        ready.await();
        long begin = timed ? System.nanoTime() : 0;
        start.countDown();
        producer.join(); // External supervisor bounds the entire JVM, including failed actors.
        consumer.join();
        long nanos = timed ? System.nanoTime() - begin : 0;
        for (Throwable failure : failures) {
            if (failure != null) throw new IllegalStateException("Actor failed", failure);
        }
        if (slot.published != iterations || slot.consumed != iterations) {
            throw new IllegalStateException("Incomplete handshake");
        }
        Files.writeString(resultFile, counters[0] + " " + counters[1] + " " + nanos + "\n");
    }

    private static int positiveInt(String value) {
        int parsed = Integer.parseInt(value);
        if (parsed <= 0) throw new IllegalArgumentException("Expected positive integer: " + value);
        return parsed;
    }

    private static String javaExecutable() {
        return Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
    }
}
