package org.hft.examples.aeron;

import org.agrona.DirectBuffer;
import org.agrona.MutableDirectBuffer;
import java.nio.ByteOrder;

/** The existing eight-field BIG_ENDIAN format; offsets are relative to each message. */
public final class MarketDataCodec {
    public static final int SIZE = 40;
    private static final ByteOrder ORDER = ByteOrder.BIG_ENDIAN;
    private MarketDataCodec() { }

    public static void encode(MutableDirectBuffer b, int o, long sequence, long timestamp) {
        b.putLong(o, sequence, ORDER);
        b.putLong(o + 8, timestamp, ORDER);
        b.putLong(o + 16, sequence + 1000, ORDER);
        b.putLong(o + 24, 10000 + sequence % 100, ORDER);
        b.putInt(o + 32, (int) (sequence % 1000 + 1), ORDER);
        b.putByte(o + 36, (byte) 1); // ADD
        b.putByte(o + 37, (byte) (sequence % 2 + 1)); // BUY / SELL
        b.putShort(o + 38, (short) 0, ORDER);
    }

    /** Synchronous validation of ALL fields against this deterministic workload. No DTO. */
    public static long validate(DirectBuffer b, int o, int length, long expected, long now) {
        if (length != SIZE) throw new IllegalStateException("Expected 40-byte message");
        long timestamp = b.getLong(o + 8, ORDER);
        if (b.getLong(o, ORDER) != expected
                || b.getLong(o + 16, ORDER) != expected + 1000
                || b.getLong(o + 24, ORDER) != 10000 + expected % 100
                || b.getInt(o + 32, ORDER) != expected % 1000 + 1
                || b.getByte(o + 36) != 1 || b.getByte(o + 37) != expected % 2 + 1
                || b.getShort(o + 38, ORDER) != 0 || now - timestamp < 0) {
            throw new IllegalStateException("Invalid message/sequence: expected " + expected);
        }
        return timestamp;
    }
}
