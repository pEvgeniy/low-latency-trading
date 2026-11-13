package org.hft.simulation;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.file.Files;
import java.nio.file.Path;
import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.Label;
import jdk.jfr.StackTrace;

/** Opt-in JFR phase boundary; excludes seed/local warmup/oracle/output. Same owner thread throughout. */
@Name("org.hft.BenchmarkMeasurement")
@Label("Benchmark measured phase")
@StackTrace(false)
final class BenchmarkMeasurementEvent extends Event {
    public String run;
    public long measuredElapsedNanos;
    public long ownerCpuNanos;
    private final ThreadMXBean threads = ManagementFactory.getThreadMXBean();
    private long cpuBefore;

    static BenchmarkMeasurementEvent create(BenchmarkConfiguration config) {
        if (!Boolean.getBoolean("llt.jfrPhase")) return null;
        var event = new BenchmarkMeasurementEvent();
        event.run = config.output().getFileName().toString();
        if (event.threads.isCurrentThreadCpuTimeSupported() && !event.threads.isThreadCpuTimeEnabled())
            event.threads.setThreadCpuTimeEnabled(true);
        return event;
    }

    void start() {
        cpuBefore = threads.isCurrentThreadCpuTimeSupported() ? threads.getCurrentThreadCpuTime() : -1;
        begin();
    }

    void stop(long elapsedNanos) {
        end();
        measuredElapsedNanos = elapsedNanos;
        ownerCpuNanos = cpuBefore < 0 ? -1 : threads.getCurrentThreadCpuTime() - cpuBefore;
    }

    void write(Path output) throws Exception {
        Files.writeString(output.resolve("owner-cpu.properties"), "ownerCpuNanos=" + ownerCpuNanos
                + "\nmeasuredElapsedNanos=" + measuredElapsedNanos + "\n");
    }
}
