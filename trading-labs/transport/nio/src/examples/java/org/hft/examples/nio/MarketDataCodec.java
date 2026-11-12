package org.hft.examples.nio;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.hft.experiments.orderbook.BookEvent;
import org.hft.experiments.orderbook.Side;

/** Our educational ADD format; independent of the benchmark decoders. */
public final class MarketDataCodec {
    public static final int MESSAGE_BYTES = 40;

    /** Detached values: safe to keep after the receive buffer is reused. */
    public record ReceivedAdd(long sequence, long timestamp, BookEvent.Add event) {}

    private MarketDataCodec() {}

    /** Reads one body at the current position, advancing it by 40 bytes. */
    public static ReceivedAdd decode(ByteBuffer buffer) throws IOException {
        if (buffer.order() != ByteOrder.BIG_ENDIAN || buffer.remaining() < MESSAGE_BYTES) {
            throw new IOException("Expected 40 bytes in BIG_ENDIAN order");
        }

        long sequence = buffer.getLong();
        long timestamp = buffer.getLong();
        long orderId = buffer.getLong();
        long priceTicks = buffer.getLong();
        int quantity = buffer.getInt();
        byte eventType = buffer.get();
        byte sideCode = buffer.get();
        short reserved = buffer.getShort();

        if (sequence <= 0 || orderId <= 0 || priceTicks <= 0 || quantity <= 0
                || eventType != 1 || reserved != 0 || (sideCode != 1 && sideCode != 2)) {
            throw new IOException("Invalid ADD message");
        }
        Side side = sideCode == 1 ? Side.BUY : Side.SELL;
        return new ReceivedAdd(sequence, timestamp, new BookEvent.Add(orderId, side, priceTicks, quantity));
    }
}
