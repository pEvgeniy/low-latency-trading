package org.hft.examples.netty;

import io.netty.buffer.ByteBuf;
import java.io.IOException;

/** Educational BIG_ENDIAN ADD format, independent of domain classes and experiments. */
public final class MarketDataCodec {
    public static final int MESSAGE_BYTES = 40;
    public static final byte ADD = 1, BUY = 1, SELL = 2;

    private MarketDataCodec() { }

    /** Reads exactly one UDP body. The caller owns the buffer and releases it afterwards. */
    public static void decode(ByteBuf body, AddConsumer consumer) throws IOException {
        if (body.readableBytes() != MESSAGE_BYTES) {
            throw new IOException("Expected exactly 40 bytes");
        }

        long sequence = body.readLong();
        long timestamp = body.readLong();
        long orderId = body.readLong();
        long priceTicks = body.readLong();
        int quantity = body.readInt();
        byte eventType = body.readByte();
        byte side = body.readByte();
        short reserved = body.readShort();

        if (sequence <= 0 || orderId <= 0 || priceTicks <= 0 || quantity <= 0
                || eventType != ADD || (side != BUY && side != SELL) || reserved != 0) {
            throw new IOException("Invalid ADD message");
        }
        consumer.onAdd(sequence, timestamp, orderId, priceTicks, quantity, side);
    }
}
