package org.hft.experiments.decoding;

import java.nio.ByteBuffer;

/** Reusable primitive snapshot. Single-thread ownership; overwritten on the next decode. */
public final class PrimitiveEventDecoder {
    private long sequence, timestamp, orderId, priceTicks;
    private int quantity;
    private byte eventType, side;
    private short reserved;

    public void decode(ByteBuffer buffer, int offset) {
        Event40.check(buffer, offset);
        sequence = buffer.getLong(offset);
        timestamp = buffer.getLong(offset + 8);
        orderId = buffer.getLong(offset + 16);
        priceTicks = buffer.getLong(offset + 24);
        quantity = buffer.getInt(offset + 32);
        eventType = buffer.get(offset + 36);
        side = buffer.get(offset + 37);
        reserved = buffer.getShort(offset + 38);
    }

    public long sequence() { return sequence; }
    public long timestamp() { return timestamp; }
    public long orderId() { return orderId; }
    public long priceTicks() { return priceTicks; }
    public int quantity() { return quantity; }
    public byte eventType() { return eventType; }
    public byte side() { return side; }
    public short reserved() { return reserved; }
}
