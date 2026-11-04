package org.hft.benchmarks.transport;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;

final class MetricsCollector {
    final ThreadMXBean cpu = ManagementFactory.getThreadMXBean();
    final com.sun.management.ThreadMXBean allocation;
    final boolean cpuAvailable;

    MetricsCollector() {
        boolean supported = cpu.isCurrentThreadCpuTimeSupported();
        try { if (supported && !cpu.isThreadCpuTimeEnabled()) cpu.setThreadCpuTimeEnabled(true); }
        catch (UnsupportedOperationException | SecurityException ex) { supported = false; }
        cpuAvailable = supported && cpu.isThreadCpuTimeEnabled();
        com.sun.management.ThreadMXBean candidate = cpu instanceof com.sun.management.ThreadMXBean bean ? bean : null;
        try {
            if (candidate != null && candidate.isThreadAllocatedMemorySupported()) {
                if (!candidate.isThreadAllocatedMemoryEnabled()) candidate.setThreadAllocatedMemoryEnabled(true);
            } else candidate = null;
        } catch (UnsupportedOperationException | SecurityException ex) { candidate = null; }
        allocation = candidate;
    }

    long bytes() { return allocation == null ? -1 : allocation.getCurrentThreadAllocatedBytes(); }
    long cpuNanos() { return cpuAvailable ? cpu.getCurrentThreadCpuTime() : -1; }
    static long delta(long before, long after) { return before < 0 || after < before ? -1 : after - before; }
    static String value(long value) { return value < 0 ? "UNAVAILABLE" : Long.toString(value); }

    record Gc(long count, long millis) { }
    static Gc gc() {
        long count = 0, time = 0;
        for (var bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            long c = bean.getCollectionCount(), t = bean.getCollectionTime();
            count = count < 0 || c < 0 ? -1 : count + c;
            time = time < 0 || t < 0 ? -1 : time + t;
        }
        return new Gc(count, time);
    }
}
