package org.hft.experiments.decoding;

import java.nio.ByteBuffer;

/**
 * Borrowed view, not a snapshot. Single-thread ownership. Read all fields before rewrap or
 * buffer reuse; caller keeps bytes, limit and byte order stable while the view is in use.
 */
public final class FlyweightEventDecoder {
    private ByteBuffer buffer;
    private int offset;

    public FlyweightEventDecoder wrap(ByteBuffer buffer, int offset) {
        Event40.check(buffer, offset);
        this.buffer = buffer;
        this.offset = offset;
        return this;
    }

    public long sequence() {
        return buffer.getLong(offset);
    }

    public long timestamp() {
        return buffer.getLong(offset + 8);
    }

    public long orderId() {
        return buffer.getLong(offset + 16);
    }

    public long priceTicks() {
        return buffer.getLong(offset + 24);
    }

    public int quantity() {
        return buffer.getInt(offset + 32);
    }

    public byte eventType() {
        return buffer.get(offset + 36);
    }

    public byte side() {
        return buffer.get(offset + 37);
    }

    public short reserved() {
        return buffer.getShort(offset + 38);
    }
}
