package org.hft.concurrent;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Arrays;
import java.util.Objects;
import java.util.function.LongConsumer;

/**
 * Bounded ticket FIFO for multiple producers and exactly one consumer.
 * Safely publish the buffer before use. The consumer owns its reusable Message.
 * Valid production offer/poll paths allocate nothing after initialization.
 * A producer stopped after claim holds up the FIFO: this is not a lock-free queue.
 */
public final class MpscRingBuffer {
    public static final int DEFAULT_CAPACITY = 1024;
    private static final VarHandle PRODUCER_SEQUENCE;
    private static final VarHandle CONSUMER_SEQUENCE;
    private static final VarHandle PUBLISHED = MethodHandles.arrayElementVarHandle(long[].class);

    static {
        try {
            var lookup = MethodHandles.lookup();
            PRODUCER_SEQUENCE = lookup.findVarHandle(MpscRingBuffer.class, "producerSequence", long.class);
            CONSUMER_SEQUENCE = lookup.findVarHandle(MpscRingBuffer.class, "consumerSequence", long.class);
        } catch (ReflectiveOperationException error) {
            throw new ExceptionInInitializerError(error);
        }
    }

    private final long[] entries;
    private final long[] published;
    private final int capacity;
    private final int mask;
    private final LongConsumer afterClaim;
    private long producerSequence;
    private long consumerSequence;

    public MpscRingBuffer() { this(DEFAULT_CAPACITY); }

    public MpscRingBuffer(int capacity) { this(capacity, null); }

    // Test seam only. A throwing/non-returning hook leaves a permanent publication hole.
    MpscRingBuffer(int capacity, LongConsumer afterClaim) {
        if (capacity <= 0 || (capacity & (capacity - 1)) != 0 || capacity > Integer.MAX_VALUE / 2) {
            throw new IllegalArgumentException("capacity must be a positive power of two <= 2^29");
        }
        this.capacity = capacity;
        this.mask = capacity - 1;
        this.entries = new long[capacity * 2];
        this.published = new long[capacity];
        Arrays.fill(published, -1L); // No cell initially contains ticket 0 or later.
        this.afterClaim = afterClaim;
    }

    public int capacity() { return capacity; }

    /**
     * False means full was observed, counting reservations as occupied cells.
     * CAS retries can starve an individual producer; a successful claim must be published.
     */
    public boolean offer(long bid, long ask) {
        long ticket;
        do {
            ticket = (long) PRODUCER_SEQUENCE.getVolatile(this);
            long consumed = (long) CONSUMER_SEQUENCE.getAcquire(this);
            if (ticket - consumed >= capacity) return false;
        } while (!PRODUCER_SEQUENCE.compareAndSet(this, ticket, ticket + 1));
        if (afterClaim != null) afterClaim.accept(ticket);
        int slot = (int) ticket & mask;
        int offset = slot * 2;
        entries[offset] = bid;
        entries[offset + 1] = ask;
        // Publishing this ticket does not publish earlier producers' cells.
        PUBLISHED.setRelease(published, slot, ticket);
        return true;
    }

    /**
     * Consumer only; never skips a ticket. EMPTY/PENDING leave target unchanged.
     * Null is rejected before releasing a cell. Statuses describe observed state.
     */
    public PollResult poll(Message target) {
        Objects.requireNonNull(target, "target");
        long ticket = consumerSequence;
        int slot = (int) ticket & mask;
        if ((long) PUBLISHED.getAcquire(published, slot) != ticket) {
            return (long) PRODUCER_SEQUENCE.getAcquire(this) == ticket
                    ? PollResult.EMPTY : PollResult.PENDING;
        }
        int offset = slot * 2;
        target.bid = entries[offset];
        target.ask = entries[offset + 1];
        // A producer must acquire this boundary before overwriting the cell.
        CONSUMER_SEQUENCE.setRelease(this, ticket + 1);
        // Do not clear published: the ticket identifies the slot generation.
        return PollResult.SUCCESS;
    }

    public enum PollResult { SUCCESS, EMPTY, PENDING }

    /** Values remain valid until the next successful poll into this target. */
    public static final class Message {
        private long bid;
        private long ask;

        public long bid() { return bid; }
        public long ask() { return ask; }
    }
}
