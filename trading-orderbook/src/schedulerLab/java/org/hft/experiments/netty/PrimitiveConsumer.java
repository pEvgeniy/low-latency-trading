package org.hft.experiments.netty;

/** Synchronous callback on the receiver thread. No buffer ownership escapes the receiver. */
@FunctionalInterface
public interface PrimitiveConsumer {
    void accept(long sequence, long timestamp, long orderId, long priceTicks, int quantity, byte side);
}
