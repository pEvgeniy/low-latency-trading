package org.hft.marketdata.agrona;

import org.agrona.concurrent.MessageHandler;
import org.agrona.concurrent.UnsafeBuffer;
import org.agrona.concurrent.ringbuffer.ManyToOneRingBuffer;
import org.agrona.concurrent.ringbuffer.RingBuffer;
import org.agrona.concurrent.ringbuffer.RingBufferDescriptor;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;

/**
 * Binary MPSC channel: concurrent offer, exactly one non-reentrant polling consumer.
 * Safely publish the initialized channel to all workers. Callback data is borrowed
 * until onMessage returns; never retain or mutate its buffer. A throwing callback
 * is a fatal application error: Agrona read reclaims the consumed region in finally.
 */
public final class AgronaQuoteChannel {
    public static final int DATA_CAPACITY = 32 * 1024;
    public static final int MESSAGE_TYPE_ID = 1;
    public static final int PAYLOAD_BYTES = 2 * Long.BYTES;
    public static final ByteOrder BYTE_ORDER = ByteOrder.LITTLE_ENDIAN;

    private final UnsafeBuffer buffer;
    private final ManyToOneRingBuffer ring;
    private final MessageHandler handler;

    public AgronaQuoteChannel(MessageHandler handler) {
        this.handler = Objects.requireNonNull(handler);
        buffer = new UnsafeBuffer(ByteBuffer.allocateDirect(DATA_CAPACITY + RingBufferDescriptor.TRAILER_LENGTH));
        ring = new ManyToOneRingBuffer(buffer);
    }

    /** False means insufficient capacity; caller decides whether/when to retry. */
    public boolean offer(long bid, long ask) {
        int index = tryClaim();
        if (index == RingBuffer.INSUFFICIENT_CAPACITY) return false;
        boolean committed = false;
        try {
            writeClaim(index, bid, ask);
            commit(index);
            committed = true;
            return true;
        } finally {
            if (!committed) abort(index);
        }
    }

    /** At most limit delivered messages; zero can also mean a claim hole or padding. */
    public int poll(int limit) {
        if (limit <= 0) throw new IllegalArgumentException("positive poll limit required");
        return ring.read(handler, limit);
    }

    // Package-private claim protocol for deterministic tests. One owner must complete
    // each claim exactly once; indexes are valid only until that commit/abort.
    int tryClaim() { return ring.tryClaim(MESSAGE_TYPE_ID, PAYLOAD_BYTES); }
    void writeClaim(int index, long bid, long ask) {
        buffer.putLong(index, bid, BYTE_ORDER);
        buffer.putLong(index + Long.BYTES, ask, BYTE_ORDER);
    }
    void commit(int index) { ring.commit(index); }
    void abort(int index) { ring.abort(index); }
    long producerPosition() { return ring.producerPosition(); }
    long consumerPosition() { return ring.consumerPosition(); }
}
