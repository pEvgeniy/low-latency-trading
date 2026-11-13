package org.hft.simulation;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Objects;

/** Independent object-payload port of LLT-005 SpscRingBuffer release/acquire protocol.
 * Exactly one producer and consumer. Payload must be immutable after successful offer.
 * Publication release -> consumer acquire publishes payload; consumer release -> producer acquire
 * permits reuse. O(1), bounded, no allocation per offer/poll. No dependency on labs.
 */
final class PerformanceRing<T> {
    private static final VarHandle WRITE, READ;
    static {
        try {
            WRITE = MethodHandles.lookup().findVarHandle(PerformanceRing.class, "write", long.class);
            READ = MethodHandles.lookup().findVarHandle(PerformanceRing.class, "read", long.class);
        } catch (ReflectiveOperationException e) { throw new ExceptionInInitializerError(e); }
    }
    private final Object[] cells;
    private final int mask;
    private long write, read, knownRead, knownWrite;
    PerformanceRing(int capacity) {
        if (capacity < 2 || Integer.bitCount(capacity) != 1) throw new IllegalArgumentException("capacity");
        cells = new Object[capacity]; mask = capacity - 1;
    }
    boolean offer(T value) {
        Objects.requireNonNull(value);
        if (write - knownRead >= cells.length) {
            knownRead = (long) READ.getAcquire(this);
            if (write - knownRead >= cells.length) return false;
        }
        cells[(int) write & mask] = value;
        WRITE.setRelease(this, write + 1); return true;
    }
    @SuppressWarnings("unchecked") T poll() {
        if (read == knownWrite) {
            knownWrite = (long) WRITE.getAcquire(this);
            if (read == knownWrite) return null;
        }
        int slot = (int) read & mask;
        T value = (T) cells[slot]; cells[slot] = null;
        READ.setRelease(this, read + 1); return value;
    }
    int size() { return (int) ((long) WRITE.getAcquire(this) - (long) READ.getAcquire(this)); }
}
