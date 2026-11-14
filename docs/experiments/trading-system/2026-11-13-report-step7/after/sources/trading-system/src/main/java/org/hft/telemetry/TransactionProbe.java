package org.hft.telemetry;

/** Opt-in diagnostic only. Per-thread primitive counters; snapshots never expose the mutable counters. */
public final class TransactionProbe {
    public static final boolean ENABLED = Boolean.getBoolean("llt.transactionDiagnostics");
    public enum Operation { TRACKER_COPY, RISK_CALCULATE, RISK_COMMIT }
    private static final ThreadLocal<long[]> COUNTERS = ThreadLocal.withInitial(() -> new long[9]);

    private TransactionProbe() { }

    public static void record(Operation operation, long start, long entries) {
        long elapsed = System.nanoTime() - start;
        var counters = COUNTERS.get();
        int index = operation.ordinal() * 3;
        counters[index]++;
        counters[index + 1] += entries;
        counters[index + 2] += elapsed;
    }

    /** Each operation has calls, logical entries copied/visited, inclusive elapsed nanos. */
    public static long[] snapshot() { return COUNTERS.get().clone(); }
}
