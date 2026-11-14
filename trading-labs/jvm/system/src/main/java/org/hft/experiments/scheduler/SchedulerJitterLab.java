package org.hft.experiments.scheduler;

import java.util.Arrays;
import java.util.concurrent.locks.LockSupport;

/** Single-threaded independent-interval lateness experiment, not an event benchmark. */
public final class SchedulerJitterLab {
    private static final int WARMUP = 10_000;
    private static final int SAMPLES = 50_000;
    private static final long PERIOD_NS = 100_000;

    private SchedulerJitterLab() { }

    public static void main(String[] args) {
        boolean spin = parseMode(args);
        long[] lateness = new long[SAMPLES];
        long deadline = System.nanoTime() + PERIOD_NS;
        for (int i = -WARMUP; i < SAMPLES; i++) {
            while (true) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    break;
                }
                if (spin) {
                    Thread.onSpinWait();
                } else {
                    // Recheck the deadline after early/spurious wakeups.
                    LockSupport.parkNanos(remaining);
                }
            }
            long actual = System.nanoTime();
            if (i >= 0) {
                lateness[i] = Math.max(0L, actual - deadline);
            }
            // Each interval starts at the previous actual checkpoint; no catch-up.
            deadline = actual + PERIOD_NS;
        }
        Arrays.sort(lateness);
        System.out.println("Mode: " + args[0]);
        System.out.println("p50 ns: " + percentile(lateness, 50.0));
        System.out.println("p99 ns: " + percentile(lateness, 99.0));
        System.out.println("p99.9 ns: " + percentile(lateness, 99.9));
        System.out.println("max ns: " + lateness[lateness.length - 1]);
    }

    static boolean parseMode(String[] args) {
        if (args.length != 1 || !(args[0].equals("spin") || args[0].equals("park"))) {
            throw new IllegalArgumentException("Usage: spin | park");
        }
        return args[0].equals("spin");
    }

    /** Nearest rank; input must be nonempty and sorted ascending. */
    static long percentile(long[] sorted, double p) {
        if (sorted.length == 0 || !Double.isFinite(p) || p <= 0 || p > 100) {
            throw new IllegalArgumentException("Nonempty samples and 0 < percentile <= 100 required");
        }
        // Multiply before division: 99.9 / 100 * 50_000 rounds above rank 49_950.
        int index = (int) Math.ceil(p * sorted.length / 100.0) - 1;
        return sorted[Math.max(0, index)];
    }
}
