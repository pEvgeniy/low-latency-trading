package org.hft.experiments.decoding;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;

/**
 * Educational ADD wire format, not ITCH. All offsets are relative to the message start.
 */
public final class Event40 {
    public static final int SIZE = 40;
    public static final byte ADD = 1, BUY = 1, SELL = 2;

    private Event40() {
    }

    // Same framing checks for primitive decode and flyweight wrap; no domain validation.
    static void check(ByteBuffer buffer, int offset) {
        Objects.requireNonNull(buffer);
        if (buffer.order() != ByteOrder.BIG_ENDIAN) throw new IllegalArgumentException("BIG_ENDIAN required");
        if (offset < 0 || offset > buffer.limit() - SIZE) throw new IndexOutOfBoundsException("40 bytes required");
    }

    /**
     * Fixture/sender helper. Does not change position or limit.
     */
    public static void encode(ByteBuffer b, int offset, long sequence, long timestamp,
                              long orderId, long priceTicks, int quantity, byte type, byte side, short reserved) {
        check(b, offset);
        b.putLong(offset, sequence).putLong(offset + 8, timestamp).putLong(offset + 16, orderId)
                .putLong(offset + 24, priceTicks).putInt(offset + 32, quantity)
                .put(offset + 36, type).put(offset + 37, side).putShort(offset + 38, reserved);
    }
}
