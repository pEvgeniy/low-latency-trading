package org.hft.concurrent;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Objects;

/**
 * Independent object-payload port of LLT-005 release/acquire protocol; no lab dependency.
 * One producer/consumer, immutable payloads. Release publication/acquire consumption and
 * release reclamation/acquire reuse establish both required happens-before edges.
 */
public final class RuntimeSpsc<T> {
    private static final VarHandle WRITE, READ;

    static {
        try {
            WRITE = MethodHandles.lookup().findVarHandle(RuntimeSpsc.class, "write", long.class);
            READ = MethodHandles.lookup().findVarHandle(RuntimeSpsc.class, "read", long.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private final Object[] cells;
    private final int mask;
    private long write, read, knownRead, knownWrite;

    public RuntimeSpsc(int capacity) {
        if (capacity < 2 || Integer.bitCount(capacity) != 1)
            throw new IllegalArgumentException("power-of-two capacity >= 2");
        cells = new Object[capacity];
        mask = capacity - 1;
    }

    public boolean offer(T value) {
        Objects.requireNonNull(value);
        if (!hasSpace()) return false;
        cells[(int) write & mask] = value;
        WRITE.setRelease(this, write + 1);
        return true;
    }

    public boolean hasSpace() {
        if (write - knownRead >= cells.length) knownRead = (long) READ.getAcquire(this);
        return write - knownRead < cells.length;
    }

    @SuppressWarnings("unchecked")
    public T poll() {
        if (read == knownWrite) {
            knownWrite = (long) WRITE.getAcquire(this);
            if (read == knownWrite) return null;
        }
        int slot = (int) read & mask;
        T value = (T) cells[slot];
        cells[slot] = null;
        READ.setRelease(this, read + 1);
        return value;
    }

    public int size() {
        return (int) ((long) WRITE.getAcquire(this) - (long) READ.getAcquire(this));
    }
}
