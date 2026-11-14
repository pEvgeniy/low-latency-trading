package org.hft.experiments.eventstore;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;

/** 0: ID, 8: price, 16: quantity, 24: type, 25..31: reserved padding. */
abstract class PackedEventStore implements EventStore {
    static final int RECORD_BYTES = 32;
    private final int capacity;
    private final ByteBuffer buffer;

    PackedEventStore(int capacity, boolean direct) {
        int bytes = storageBytes(capacity);
        this.capacity = capacity;
        buffer = (direct ? ByteBuffer.allocateDirect(bytes) : ByteBuffer.allocate(bytes))
                .order(ByteOrder.LITTLE_ENDIAN);
    }

    static int storageBytes(int capacity) {
        if (capacity < 0) throw new IllegalArgumentException("negative capacity");
        return Math.multiplyExact(capacity, RECORD_BYTES);
    }

    private int offset(int index) {
        // Check before multiplication: a huge index must never wrap into a valid record.
        return Objects.checkIndex(index, capacity) * RECORD_BYTES;
    }

    public final void put(int index, long orderId, long priceTicks, long quantity, byte type) {
        int offset = offset(index);
        buffer.putLong(offset, orderId);
        buffer.putLong(offset + 8, priceTicks);
        buffer.putLong(offset + 16, quantity);
        buffer.put(offset + 24, type);
    }

    public final long orderId(int index) { return buffer.getLong(offset(index)); }
    public final long priceTicks(int index) { return buffer.getLong(offset(index) + 8); }
    public final long quantity(int index) { return buffer.getLong(offset(index) + 16); }
    public final byte type(int index) { return buffer.get(offset(index) + 24); }
}
