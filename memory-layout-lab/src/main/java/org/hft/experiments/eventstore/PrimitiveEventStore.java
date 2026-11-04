package org.hft.experiments.eventstore;

public final class PrimitiveEventStore implements EventStore {
    private final long[] orderIds;
    private final long[] prices;
    private final long[] quantities;
    private final byte[] types;

    public PrimitiveEventStore(int capacity) {
        if (capacity < 0) throw new IllegalArgumentException("negative capacity");
        orderIds = new long[capacity];
        prices = new long[capacity];
        quantities = new long[capacity];
        types = new byte[capacity];
    }

    public void put(int index, long orderId, long priceTicks, long quantity, byte type) {
        // All arrays have identical length: first access validates before any mutation.
        orderIds[index] = orderId;
        prices[index] = priceTicks;
        quantities[index] = quantity;
        types[index] = type;
    }

    public long orderId(int index) { return orderIds[index]; }
    public long priceTicks(int index) { return prices[index]; }
    public long quantity(int index) { return quantities[index]; }
    public byte type(int index) { return types[index]; }
}
