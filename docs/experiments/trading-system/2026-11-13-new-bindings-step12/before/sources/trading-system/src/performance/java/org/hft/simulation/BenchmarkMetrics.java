package org.hft.simulation;

import org.HdrHistogram.Histogram;
import java.util.*;
import java.nio.file.*;

/** Trading-owner confined, preallocated histograms. Nanoseconds internally, CSV microseconds. */
final class BenchmarkMetrics {
    final Map<String, Histogram> histograms = new LinkedHashMap<>();
    long consumed, orders, completed, external, dropped, rejected, notSent, fills, marketMessages, throttledDecisions, gatewayMaxQueue;
    long maxOccupancy, maxOutstanding, full, gatewayQueued, elapsedNanos, drainNanos, allocatedBytes, gcCount, gcMillis;
    boolean enabled;
    BenchmarkMetrics(boolean enabled) {
        this.enabled = enabled;
        for (String name : List.of("ingress", "book", "l2AndStrategy", "riskGateway", "decision", "tradeRoundTrip", "fullCycle", "scheduledFullCycle", "requestQueue", "matching", "transportRoundTrip"))
            histograms.put(name, new Histogram(1, 120_000_000_000L, 3));
    }
    void record(String name, long value) {
        if (!enabled) return;
        if (value < 0 || value > 120_000_000_000L) throw new IllegalStateException("latency out of histogram range " + name + "=" + value);
        histograms.get(name).recordValue(value);
    }
    void write(Path path, BenchmarkConfiguration c, long outstanding, String stateHash, long warmupFills) throws Exception {
        Files.createDirectories(path);
        var p = new Properties();
        p.setProperty("configuration", c.toString());
        p.setProperty("mode", c.mode().name()); p.setProperty("workload", c.workload().name()); p.setProperty("profile", c.profile().name());
        p.setProperty("rate", "" + c.rate()); p.setProperty("probes", "" + c.probes());
        p.setProperty("telemetry", Boolean.getBoolean("llt.snapshotTelemetry") ? "full-status" : "scalar");
        p.setProperty("windowEvents", "" + Integer.getInteger("llt.windowEvents", 0));
        p.setProperty("jvmPrewarmRounds", "" + Integer.getInteger("llt.prewarmRounds", 0));
        p.setProperty("measurementRepeats", "" + Integer.getInteger("llt.measurementRepeats", 1));
        p.setProperty("offered", "" + c.count()); p.setProperty("consumed", "" + consumed);
        p.setProperty("ordersSent", "" + orders); p.setProperty("ordersCompleted", "" + completed);
        p.setProperty("externalCommands", "" + external); p.setProperty("marketMessages", "" + marketMessages);
        p.setProperty("fills", "" + fills); p.setProperty("warmupFills", "" + warmupFills);
        p.setProperty("droppedExternal", "" + dropped); p.setProperty("rejected", "" + rejected);
        p.setProperty("notSent", "" + notSent); p.setProperty("throttledDecisions", "" + throttledDecisions); p.setProperty("gatewayMaxQueue", "" + gatewayMaxQueue);
        p.setProperty("outstanding", "" + outstanding); p.setProperty("maxOutstanding", "" + maxOutstanding);
        p.setProperty("maxQueueOccupancy", "" + maxOccupancy); p.setProperty("fullAttempts", "" + full);
        p.setProperty("gatewayQueuedAtEnd", "" + gatewayQueued);
        p.setProperty("elapsedNanos", "" + elapsedNanos); p.setProperty("drainNanos", "" + drainNanos);
        p.setProperty("tradingOwnerAllocatedBytes", "" + allocatedBytes); p.setProperty("gcCount", "" + gcCount); p.setProperty("gcCollectionMillis", "" + gcMillis);
        p.setProperty("checksum", stateHash); p.setProperty("correctness", outstanding == 0 && gatewayQueued == 0 ? "PASS" : "INCOMPLETE");
        p.setProperty("jdk", System.getProperty("java.runtime.version")); p.setProperty("os", System.getProperty("os.name") + " " + System.getProperty("os.version"));
        p.setProperty("processors", "" + Runtime.getRuntime().availableProcessors());
        p.setProperty("heapMax", "" + Runtime.getRuntime().maxMemory());
        p.setProperty("jvmArgs", java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments().toString());
        p.setProperty("collectors", java.lang.management.ManagementFactory.getGarbageCollectorMXBeans().stream().map(java.lang.management.GarbageCollectorMXBean::getName).toList().toString());
        try (var out = Files.newBufferedWriter(path.resolve("summary.properties"))) { p.store(out, "LLT-024.2 finite trace; rates denominator includes drain"); }
        var rows = new StringBuilder("metric,count,p50_us,p95_us,p99_us,p999_us,max_us,p999_tail_observations\n");
        for (var e : histograms.entrySet()) {
            var h = e.getValue(); rows.append(e.getKey()).append(',').append(h.getTotalCount());
            for (double q : new double[]{50, 95, 99, 99.9, 100}) rows.append(',').append(h.getValueAtPercentile(q) / 1000.0);
            rows.append(',').append(h.getTotalCount() / 1000.0).append('\n');
            try (var out = new java.io.PrintStream(Files.newOutputStream(path.resolve(e.getKey() + ".hgrm")))) { h.outputPercentileDistribution(out, 1000.0); }
        }
        Files.writeString(path.resolve("latencies.csv"), rows.toString());
    }
}
