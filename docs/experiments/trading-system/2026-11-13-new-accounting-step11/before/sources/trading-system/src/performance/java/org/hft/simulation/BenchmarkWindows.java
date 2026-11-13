package org.hft.simulation;

import java.lang.management.ManagementFactory;
import java.lang.management.CompilationMXBean;
import java.nio.file.Files;
import java.nio.file.Path;

/** Optional cumulative checkpoints on the DIRECT owner; storage allocated before measurement. */
final class BenchmarkWindows {
    private final int width;
    private final long[][] rows;
    private final CompilationMXBean compiler = ManagementFactory.getCompilationMXBean();
    private long previousTime, previousBytes, previousGc, previousGcMillis, previousCompilation;
    private int previousCount, used;
    private final long[][] transactionRows;
    private long[] previousTransactions;

    private BenchmarkWindows(int count, int width) {
        this.width = width;
        rows = new long[(count + width - 1) / width][7];
        transactionRows = org.hft.telemetry.TransactionProbe.ENABLED ? new long[rows.length][9] : null;
    }

    static BenchmarkWindows create(BenchmarkConfiguration config) {
        int width = Integer.getInteger("llt.windowEvents", 0);
        if (width == 0) return null;
        if (width < 1 || width > 500_000 || config.mode() != BenchmarkConfiguration.Mode.DIRECT)
            throw new IllegalArgumentException("windowEvents requires DIRECT and width 1..500000");
        if (ProcessCounters.allocated() < 0) throw new IllegalStateException("owner allocation counters unavailable");
        return new BenchmarkWindows(config.count(), width);
    }

    private long compilation() {
        return compiler != null && compiler.isCompilationTimeMonitoringSupported() ? compiler.getTotalCompilationTime() : -1;
    }

    void start(long time, long allocated, long[] gc) {
        previousTime = time; previousBytes = allocated;
        previousGc = gc[0]; previousGcMillis = gc[1]; previousCompilation = compilation();
        if (transactionRows != null) previousTransactions = org.hft.telemetry.TransactionProbe.snapshot();
    }

    boolean boundary(int processed) { return processed % width == 0; }

    void capture(int processed, long time, long allocated, long[] gc) {
        if (transactionRows != null) {
            var current = org.hft.telemetry.TransactionProbe.snapshot();
            for (int i = 0; i < 9; i++) transactionRows[used][i] = current[i] - previousTransactions[i];
            previousTransactions = current;
        }
        long compilation = compilation();
        var row = rows[used++];
        row[0] = previousCount; row[1] = processed;
        row[2] = time - previousTime; row[3] = allocated - previousBytes;
        row[4] = gc[0] - previousGc; row[5] = gc[1] - previousGcMillis;
        row[6] = compilation < 0 ? -1 : compilation - previousCompilation;
        previousCount = processed; previousTime = time; previousBytes = allocated;
        previousGc = gc[0]; previousGcMillis = gc[1]; previousCompilation = compilation;
    }

    void write(Path output) throws Exception {
        var csv = new StringBuilder("from_inclusive,to_exclusive,elapsed_nanos,allocated_bytes,gc_count,gc_millis,compilation_millis\n");
        for (int i = 0; i < used; i++) {
            for (int j = 0; j < rows[i].length; j++) {
                if (j > 0) csv.append(',');
                csv.append(rows[i][j]);
            }
            csv.append('\n');
        }
        Files.writeString(output.resolve("windows.csv"), csv);
        if (transactionRows != null) {
            var transactions = new StringBuilder("from_inclusive,to_exclusive,copy_calls,copy_entries,copy_nanos,calculate_calls,calculate_entries,calculate_nanos,commit_calls,commit_entries,commit_nanos\n");
            for (int i = 0; i < used; i++) {
                transactions.append(rows[i][0]).append(',').append(rows[i][1]);
                for (long value : transactionRows[i]) transactions.append(',').append(value);
                transactions.append('\n');
            }
            Files.writeString(output.resolve("transactions.csv"), transactions);
        }
    }
}
