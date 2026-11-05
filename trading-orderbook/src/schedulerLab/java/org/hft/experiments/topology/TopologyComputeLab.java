package org.hft.experiments.topology;

import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** Dependent integer workload; one op is one xorshift iteration, not one instruction. */
public final class TopologyComputeLab {
    private static final int BATCH = 4_096;
    private static volatile long result;

    private TopologyComputeLab() { }

    public static void main(String[] args) {
        int seconds = parseSeconds(args);
        long state = 0x9E3779B97F4A7C15L;
        long warmupStart = System.nanoTime();
        while (System.nanoTime() - warmupStart < TimeUnit.SECONDS.toNanos(2)) {
            state = processBatch(state);
        }
        // Runner waits for this marker before starting the measured competitor scenario.
        System.out.println("warmup complete");
        System.out.flush();
        long count = 0;
        long duration = TimeUnit.SECONDS.toNanos(seconds);
        long start = System.nanoTime();
        while (System.nanoTime() - start < duration) {
            state = processBatch(state);
            count += BATCH;
        }
        long elapsed = System.nanoTime() - start;
        result = state;
        System.out.printf(Locale.ROOT,
                "ops=%d elapsed=%.9f s throughput=%.6f Mops/s checksum=%d%n",
                count, elapsed / 1e9, count * 1_000.0 / elapsed, result);
    }

    static int parseSeconds(String[] args) {
        if (args.length > 1) {
            throw new IllegalArgumentException("Usage: TopologyComputeLab [positive measureSeconds]");
        }
        int seconds = args.length == 0 ? 5 : Integer.parseInt(args[0]);
        if (seconds <= 0) {
            throw new IllegalArgumentException("measureSeconds must be positive");
        }
        return seconds;
    }

    static long processBatch(long state) {
        for (int i = 0; i < BATCH; i++) {
            state ^= state << 13;
            state ^= state >>> 7;
            state ^= state << 17;
        }
        return state;
    }
}
