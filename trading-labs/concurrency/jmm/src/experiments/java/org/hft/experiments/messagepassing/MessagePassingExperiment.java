package org.hft.experiments.messagepassing;

import java.io.BufferedWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

/** Observation harness, not a JMM proof or a latency benchmark. */
public final class MessagePassingExperiment {
    private enum Variant { VOLATILE, PLAIN, REORDERED }

    private MessagePassingExperiment() { }

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("--worker")) {
            runWorker(Variant.valueOf(args[1]), positiveInt(args[2]),
                    positiveInt(args[3]), Path.of(args[4]));
            return;
        }
        int iterations = args.length > 0 ? positiveInt(args[0]) : 10_000;
        int threadTimeout = args.length > 1 ? positiveInt(args[1]) : 1_000;
        int processTimeout = args.length > 2 ? positiveInt(args[2]) : 120_000;
        Path output = Path.of(args.length > 3 ? args[3] : "build/reports/message-passing")
                .toAbsolutePath();
        Files.createDirectories(output);
        StringBuilder report = new StringBuilder("LLT-004.1 — Message Passing\n\nIterations: ")
                .append(iterations).append('\n');
        String[] labels = {"A (volatile)", "B (plain)", "C (reordered)"};
        for (Variant variant : Variant.values()) {
            Path progress = output.resolve(variant.name().toLowerCase() + ".progress");
            Files.writeString(progress, "");
            while (Files.size(progress) < iterations) {
                int remaining = iterations - Math.toIntExact(Files.size(progress));
                Process worker = new ProcessBuilder(javaExecutable(), "-cp",
                        System.getProperty("java.class.path"), MessagePassingExperiment.class.getName(),
                        "--worker", variant.name(), Integer.toString(remaining),
                        Integer.toString(threadTimeout), progress.toString())
                        .redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.appendTo(output.resolve("workers.log").toFile()))
                        .start();
                boolean completed;
                try {
                    completed = worker.waitFor(processTimeout, TimeUnit.MILLISECONDS);
                } finally {
                    // Also clean up if the supervising thread is interrupted.
                    if (worker.isAlive()) {
                        worker.destroyForcibly();
                        if (!worker.waitFor(10, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("Could not terminate worker JVM");
                        }
                    }
                }
                if (!completed) {
                    // JVM startup or harness failure is not a measured message-passing outcome.
                    throw new IllegalStateException("External JVM timeout for " + variant
                            + "; partial outcomes preserved in " + progress);
                } else if (worker.exitValue() != 0) {
                    throw new IllegalStateException("Worker failed; see " + output.resolve("workers.log"));
                }
            }
            String outcomes = Files.readString(progress);
            long success = outcomes.chars().filter(c -> c == 'S').count();
            long invalid = outcomes.chars().filter(c -> c == 'I').count();
            long timeouts = outcomes.chars().filter(c -> c == 'T').count();
            if (outcomes.length() != iterations || success + invalid + timeouts != iterations) {
                throw new IllegalStateException("Invalid worker progress");
            }
            report.append("\nExperiment ").append(labels[variant.ordinal()]).append(":\n")
                    .append("  Success: ").append(success).append('\n')
                    .append("  Invalid: ").append(invalid).append('\n')
                    .append("  Timeouts: ").append(timeouts).append('\n');
        }
        Files.writeString(output.resolve("results.txt"), report);
        Files.writeString(output.resolve("environment.txt"),
                "java.runtime.version=" + System.getProperty("java.runtime.version")
                        + "\njava.vendor=" + System.getProperty("java.vendor")
                        + "\nos=" + System.getProperty("os.name") + " " + System.getProperty("os.version")
                        + "\narch=" + System.getProperty("os.arch")
                        + "\nthreadTimeoutMillis=" + threadTimeout
                        + "\nprocessTimeoutMillis=" + processTimeout + "\n");
        System.out.print(report);
    }

    private static void runWorker(Variant variant, int iterations, int timeoutMillis, Path progress)
            throws Exception {
        try (BufferedWriter writer = Files.newBufferedWriter(progress, StandardOpenOption.APPEND)) {
            for (int i = 0; i < iterations; i++) {
                char outcome = runTrial(variant, timeoutMillis);
                writer.write(outcome);
                writer.flush(); // Outside both actors; preserves results if this JVM is killed.
                if (outcome == 'T') {
                    return; // Abandon daemon spinner with its JVM; restart remaining trials externally.
                }
            }
        }
    }

    private static char runTrial(Variant variant, int timeoutMillis) throws InterruptedException {
        int[] observed = {-1}; // Consumer writes; supervisor reads only after successful join.
        Runnable produce;
        Runnable consume;
        if (variant == Variant.PLAIN) {
            PlainMessage message = new PlainMessage();
            produce = () -> {
                message.data = 42;
                message.ready = true;
            };
            consume = () -> {
                while (!message.ready) {
                    Thread.onSpinWait();
                }
                observed[0] = message.data;
            };
        } else {
            Message message = new Message();
            produce = variant == Variant.REORDERED ? () -> {
                message.ready = true;
                message.data = 42;
            } : () -> {
                message.data = 42;
                message.ready = true;
            };
            consume = () -> {
                while (!message.ready) {
                    Thread.onSpinWait();
                }
                observed[0] = message.data;
            };
        }
        Thread consumer = new Thread(consume, "consumer");
        Thread producer = new Thread(produce, "producer");
        consumer.setDaemon(true);
        producer.setDaemon(true);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        consumer.start();
        producer.start(); // No producer join or extra publication before consumer reads data.
        if (!joinUntil(consumer, deadline) || !joinUntil(producer, deadline)) {
            return 'T';
        }
        if (observed[0] == -1) {
            throw new IllegalStateException("Consumer terminated without recording a value");
        }
        return observed[0] == 42 ? 'S' : 'I';
    }

    private static boolean joinUntil(Thread thread, long deadline) throws InterruptedException {
        long remaining = deadline - System.nanoTime();
        return remaining > 0 ? thread.join(Duration.ofNanos(remaining)) : !thread.isAlive();
    }

    private static int positiveInt(String value) {
        int result = Integer.parseInt(value);
        if (result <= 0) {
            throw new IllegalArgumentException("Expected positive integer: " + value);
        }
        return result;
    }

    private static String javaExecutable() {
        return Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
    }
}
