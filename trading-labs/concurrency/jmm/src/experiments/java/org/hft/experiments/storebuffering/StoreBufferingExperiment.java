package org.hft.experiments.storebuffering;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Phaser;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Observed outcomes on this JVM, not a JMM proof or a latency benchmark. */
public final class StoreBufferingExperiment {
    private StoreBufferingExperiment() { }

    private abstract static class State {
        // Single writer per result; the finish phase publishes both to the coordinator.
        int r1;
        int r2;
        abstract void reset();
        abstract void actor1();
        abstract void actor2();
    }

    private static final class PlainState extends State {
        int x;
        int y;
        @Override void reset() { x = 0; y = 0; }
        @Override void actor1() { x = 1; r1 = y; }
        @Override void actor2() { y = 1; r2 = x; }
    }

    private static final class VolatileState extends State {
        volatile int x;
        volatile int y;
        @Override void reset() { x = 0; y = 0; }
        @Override void actor1() { x = 1; r1 = y; }
        @Override void actor2() { y = 1; r2 = x; }
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 2) {
            throw new IllegalArgumentException("Usage: [positive iterations] [output directory]");
        }
        int iterations = args.length > 0 ? Integer.parseInt(args[0]) : 1_000_000;
        if (iterations <= 0) {
            throw new IllegalArgumentException("iterations must be positive");
        }
        Path output = Path.of(args.length > 1 ? args[1] : "build/reports/store-buffering")
                .toAbsolutePath();
        Files.createDirectories(output);
        // Remove an earlier success report before starting a possibly failing run.
        Files.deleteIfExists(output.resolve("results.txt"));
        Files.writeString(output.resolve("environment.txt"),
                "java.runtime.version=" + System.getProperty("java.runtime.version")
                        + "\njava.vendor=" + System.getProperty("java.vendor")
                        + "\nos=" + System.getProperty("os.name") + " " + System.getProperty("os.version")
                        + "\narch=" + System.getProperty("os.arch")
                        + "\navailableProcessors=" + Runtime.getRuntime().availableProcessors()
                        + "\njvmArgs=" + ManagementFactory.getRuntimeMXBean().getInputArguments()
                        + "\niterationsPerVariant=" + iterations + "\n");
        StringBuilder report = new StringBuilder("Store Buffering\nIterations per variant: ")
                .append(iterations).append("\nvariant\t(0,0)\t(0,1)\t(1,0)\t(1,1)\n");
        for (boolean useVolatile : new boolean[]{false, true}) {
            long[] counts = run(useVolatile ? new VolatileState() : new PlainState(), iterations);
            String label = useVolatile ? "volatile" : "plain";
            String row = label + "\t" + counts[0] + "\t" + counts[1]
                    + "\t" + counts[2] + "\t" + counts[3] + "\n";
            Files.writeString(output.resolve(label + ".txt"), row);
            report.append(row);
            System.out.print(row);
            if (useVolatile && counts[0] != 0) {
                throw new IllegalStateException("Forbidden volatile (0,0); inspect harness/JVM");
            }
        }
        Files.writeString(output.resolve("results.txt"), report
                + "\nAbsence of plain (0,0) does not prove it impossible.\n");
    }

    private static long[] run(State state, int iterations) throws Exception {
        Phaser phases = new Phaser(3); // coordinator + two long-lived actors
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread first = worker("store-buffering-1", phases, failure, iterations, state::actor1);
        Thread second = worker("store-buffering-2", phases, failure, iterations, state::actor2);
        long[] counts = new long[4];
        try {
            first.start();
            second.start();
            for (int i = 0; i < iterations; i++) {
                state.reset();
                state.r1 = -1;
                state.r2 = -1;
                awaitPhase(phases, failure); // publishes reset; releases both actors
                awaitPhase(phases, failure); // publishes results; actors wait at next start
                int r1 = state.r1;
                int r2 = state.r2;
                if ((r1 != 0 && r1 != 1) || (r2 != 0 && r2 != 1)) {
                    throw new IllegalStateException("Invalid result: " + r1 + "," + r2);
                }
                counts[(r1 << 1) | r2]++;
            }
        } finally {
            phases.forceTermination();
            first.join(5_000);
            second.join(5_000);
        }
        if (first.isAlive() || second.isAlive() || failure.get() != null) {
            throw new IllegalStateException("Actor failed or did not stop", failure.get());
        }
        if (counts[0] + counts[1] + counts[2] + counts[3] != iterations) {
            throw new IllegalStateException("Outcome count mismatch");
        }
        return counts;
    }

    private static void awaitPhase(Phaser phases, AtomicReference<Throwable> failure)
            throws Exception {
        // Timeout is a harness failure, never a fifth litmus outcome.
        int next = phases.awaitAdvanceInterruptibly(phases.arrive(), 30, TimeUnit.SECONDS);
        if (next < 0) {
            throw new IllegalStateException("Experiment terminated", failure.get());
        }
    }

    private static Thread worker(String name, Phaser phases, AtomicReference<Throwable> failure,
                                 int iterations, Runnable actor) {
        Thread thread = new Thread(() -> {
            try {
                for (int i = 0; i < iterations; i++) {
                    if (phases.arriveAndAwaitAdvance() < 0) return;
                    actor.run(); // No harness synchronization between store and load.
                    if (phases.arriveAndAwaitAdvance() < 0) return;
                }
            } catch (Throwable error) {
                failure.compareAndSet(null, error);
                phases.forceTermination();
            }
        }, name);
        thread.setDaemon(true); // A harness failure must not keep the JVM alive.
        return thread;
    }
}
