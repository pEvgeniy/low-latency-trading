package org.hft.concurrent;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Objects;

/**
 * Bounded bid/ask FIFO for exactly one producer and one consumer.
 * Safely publish the buffer before use. Only the producer may call offer;
 * only the consumer may call poll. Neither operation waits or allocates on valid input.
 */
public final class SpscRingBuffer {
    public static final int DEFAULT_CAPACITY = 1024;
    private static final VarHandle PRODUCER_SEQUENCE;
    private static final VarHandle CONSUMER_SEQUENCE;

    static {
        try {
            var lookup = MethodHandles.lookup();
            PRODUCER_SEQUENCE = lookup.findVarHandle(SpscRingBuffer.class, "producerSequence", long.class);
            CONSUMER_SEQUENCE = lookup.findVarHandle(SpscRingBuffer.class, "consumerSequence", long.class);
        } catch (ReflectiveOperationException error) {
            throw new ExceptionInInitializerError(error);
        }
    }

    private final long[] entries;
    private final int capacity;
    private final int mask;
    private long producerSequence;
    private long consumerSequence;
    private long cachedConsumerSequence; // Only Producer accesses this cached release boundary.
    private long cachedProducerSequence; // Only Consumer accesses this cached publication boundary.

    public SpscRingBuffer() {
        this(DEFAULT_CAPACITY);
    }

    /** Capacity must be a positive power of two with a representable capacity * 2. */
    public SpscRingBuffer(int capacity) {
        if (capacity <= 0 || (capacity & (capacity - 1)) != 0 || capacity > Integer.MAX_VALUE / 2) {
            throw new IllegalArgumentException("capacity must be a positive power of two <= 2^29");
        }
        this.capacity = capacity;
        this.mask = capacity - 1;
        this.entries = new long[capacity * 2];
    }

    public int capacity() {
        return capacity;
    }

    /** Producer only. False means full was observed; no payload is changed on failure. */
    public boolean offer(long bid, long ask) {
        long producer = producerSequence; // Only this thread writes this cursor.
        // The cached boundary is conservative; refresh only when all known free cells are used.
        // Modular subtraction remains valid across signed long overflow: distance is <= capacity.
        if (producer - cachedConsumerSequence >= capacity) {
            cachedConsumerSequence = (long) CONSUMER_SEQUENCE.getAcquire(this);
            if (producer - cachedConsumerSequence >= capacity) {
                return false;
            }
        }
        int offset = ((int) producer & mask) * 2;
        entries[offset] = bid;
        entries[offset + 1] = ask;
        PRODUCER_SEQUENCE.setRelease(this, producer + 1);
        return true;
    }

    /**
     * Consumer only. Copies into a consumer-owned reusable target before releasing the cell.
     * False means empty was observed and leaves target unchanged. Null is always rejected.
     */
    public boolean poll(Message target) {
        Objects.requireNonNull(target, "target");
        long consumer = consumerSequence; // Only this thread writes this cursor.
        // One acquire publishes the entire known prefix; later polls may consume that prefix.
        if (consumer == cachedProducerSequence) {
            cachedProducerSequence = (long) PRODUCER_SEQUENCE.getAcquire(this);
            if (consumer == cachedProducerSequence) {
                return false;
            }
        }
        int offset = ((int) consumer & mask) * 2;
        target.bid = entries[offset];
        target.ask = entries[offset + 1];
        CONSUMER_SEQUENCE.setRelease(this, consumer + 1);
        return true;
    }

    /** Owned by the consumer; getters remain valid until the next successful poll into this target. */
    public static final class Message {
        private long bid;
        private long ask;

        public long bid() { return bid; }
        public long ask() { return ask; }
    }
}
