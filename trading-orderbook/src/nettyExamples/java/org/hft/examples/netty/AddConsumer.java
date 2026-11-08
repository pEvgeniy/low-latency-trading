package org.hft.examples.netty;

/** Called synchronously on the receiver EventLoop; only copied primitive values escape. */
@FunctionalInterface
public interface AddConsumer {
    void onAdd(long sequence, long timestamp, long orderId, long priceTicks, int quantity, byte side);
}
