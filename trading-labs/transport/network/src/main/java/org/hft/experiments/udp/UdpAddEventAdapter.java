package org.hft.experiments.udp;

import org.hft.experiments.decoding.Event40;
import org.hft.experiments.decoding.FlyweightEventDecoder;
import org.hft.experiments.orderbook.BookEvent;
import org.hft.experiments.orderbook.Side;

import java.nio.ByteBuffer;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Synchronous receiver-thread adapter. Domain validation/allocation are outside decoder JMH.
 */
final class UdpAddEventAdapter {
    private final FlyweightEventDecoder decoder = new FlyweightEventDecoder();
    private final Consumer<BookEvent> handler;

    UdpAddEventAdapter(Consumer<BookEvent> handler) {
        this.handler = Objects.requireNonNull(handler);
    }

    boolean dispatch(ByteBuffer buffer, int count, long now, int seconds) {
        if (buffer.remaining() != Event40.SIZE) return false;
        decoder.wrap(buffer, buffer.position());
        long elapsed = now - decoder.timestamp();
        if (decoder.sequence() <= 0 || decoder.sequence() > count || elapsed < 0
                || elapsed > TimeUnit.SECONDS.toNanos(seconds) || decoder.orderId() <= 0
                || decoder.priceTicks() <= 0 || decoder.quantity() <= 0
                || decoder.eventType() != Event40.ADD || decoder.reserved() != 0
                || (decoder.side() != Event40.BUY && decoder.side() != Event40.SELL)) return false;
        handler.accept(new BookEvent.Add(decoder.orderId(),
                decoder.side() == Event40.BUY ? Side.BUY : Side.SELL, decoder.priceTicks(), decoder.quantity()));
        return true;
    }
}
