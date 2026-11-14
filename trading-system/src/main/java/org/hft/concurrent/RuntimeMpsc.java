package org.hft.concurrent;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * LLT-007 ticket protocol with immutable object payloads. FIFO never skips a claimed ticket.
 * A producer paused after CAS can hold up the queue: bounded, not claimed lock-free.
 */
public final class RuntimeMpsc<T> {
    private final AtomicLong producer = new AtomicLong(), consumer = new AtomicLong();
    private final AtomicLongArray published;
    private final Object[] cells;
    private final int mask;

    public RuntimeMpsc(int capacity) {
        if (capacity < 2 || Integer.bitCount(capacity) != 1) throw new IllegalArgumentException("capacity");
        cells = new Object[capacity];
        mask = capacity - 1;
        published = new AtomicLongArray(capacity);
        for (int i = 0; i < capacity; i++) published.set(i, -1);
    }

    public boolean offer(T value) {
        Objects.requireNonNull(value);
        long ticket;
        do {
            ticket = producer.get();
            if (ticket - consumer.get() >= cells.length) return false;
        } while (!producer.compareAndSet(ticket, ticket + 1));
        int slot = (int) ticket & mask;
        cells[slot] = value;
        published.setRelease(slot, ticket);
        return true;
    }

    @SuppressWarnings("unchecked")
    public T poll() {
        long ticket = consumer.get();
        int slot = (int) ticket & mask;
        if (published.getAcquire(slot) != ticket) return null;
        T value = (T) cells[slot];
        cells[slot] = null;
        consumer.setRelease(ticket + 1);
        return value;
    }
}
