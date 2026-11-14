package org.hft.experiments.eventstore;

import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import org.openjdk.jol.info.ClassLayout;
import org.openjdk.jol.vm.VM;

/** Separate from JMH: shallow-size accounting and warmed thread allocation deltas. */
public final class EventStoreDiagnostics {
    private static volatile long sink;

    public static void main(String[] args) {
        System.out.println(System.getProperty("java.runtime.version"));
        System.out.println(VM.current().details());
        System.out.println("variant,size,estimatedHeapBytes,directPayloadBytes,allocatedBytes,operations");
        for (int size : new int[]{1024, 65536, 1048576}) {
            inspect("object", size, new ObjectEventStore(size));
            inspect("primitive", size, new PrimitiveEventStore(size));
            inspect("heapPacked", size, new HeapPackedEventStore(size));
            inspect("direct", size, new DirectEventStore(size));
        }
    }

    private static void inspect(String variant, int size, EventStore store) {
        long heap = ClassLayout.parseInstance(store).instanceSize();
        long direct = 0;
        switch (variant) {
            case "object" -> heap += ClassLayout.parseInstance(new MarketEvent[size]).instanceSize()
                    + size * ClassLayout.parseClass(MarketEvent.class).instanceSize();
            case "primitive" -> heap += 3 * ClassLayout.parseInstance(new long[size]).instanceSize()
                    + ClassLayout.parseInstance(new byte[size]).instanceSize();
            case "heapPacked" -> heap += ClassLayout.parseInstance(ByteBuffer.allocate(0)).instanceSize()
                    + ClassLayout.parseInstance(new byte[size * 32]).instanceSize();
            case "direct" -> {
                heap += ClassLayout.parseInstance(ByteBuffer.allocateDirect(0)).instanceSize();
                direct = (long) size * 32;
            }
            default -> throw new IllegalArgumentException(variant);
        }
        var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        if (!bean.isThreadAllocatedMemorySupported()) throw new IllegalStateException("allocation counter unsupported");
        bean.setThreadAllocatedMemoryEnabled(true);
        long thread = Thread.currentThread().threadId();
        for (int i = 0; i < 20000; i++) sink = exercise(store, size, i);
        // Several trials expose residual warmup noise instead of hiding it in an average.
        for (int trial = 0; trial < 5; trial++) {
            long before = bean.getThreadAllocatedBytes(thread);
            long sum = 0;
            for (int i = 0; i < 1000000; i++) sum += exercise(store, size, i);
            long bytes = bean.getThreadAllocatedBytes(thread) - before;
            sink = sum;
            System.out.printf("%s,%d,%d,%d,%d,1000000%n", variant, size, heap, direct, bytes);
        }
    }

    private static long exercise(EventStore s, int size, int n) {
        int i = n & (size - 1);
        s.put(i, n, n + 10L, n + 20L, (byte) n);
        return s.orderId(i) + s.priceTicks(i) + s.quantity(i) + s.type(i);
    }
}
