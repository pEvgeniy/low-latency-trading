package org.hft.simulation;

import java.lang.management.ManagementFactory;

/** Owner allocation delta; GC time is collector-reported collection time, not a pause histogram. */
final class ProcessCounters {
    static long allocated() {
        var bean = ManagementFactory.getThreadMXBean();
        if (bean instanceof com.sun.management.ThreadMXBean b && b.isThreadAllocatedMemorySupported()) {
            if (!b.isThreadAllocatedMemoryEnabled()) b.setThreadAllocatedMemoryEnabled(true);
            return b.getThreadAllocatedBytes(Thread.currentThread().threadId());
        }
        return -1;
    }
    static long[] gc() {
        long count = 0, millis = 0;
        for (var bean : ManagementFactory.getGarbageCollectorMXBeans()) { count += Math.max(0, bean.getCollectionCount()); millis += Math.max(0, bean.getCollectionTime()); }
        return new long[]{count, millis};
    }
}
