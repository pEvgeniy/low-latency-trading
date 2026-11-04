package org.hft.experiments.eventstore;

public final class ObjectEventStore implements EventStore {
    private final MarketEvent[] events;

    public ObjectEventStore(int capacity) {
        if (capacity < 0) throw new IllegalArgumentException("negative capacity");
        events = new MarketEvent[capacity];
        for (int i = 0; i < capacity; i++) events[i] = new MarketEvent();
    }

    public void put(int index, long orderId, long priceTicks, long quantity, byte type) {
        MarketEvent event = events[index];
        event.orderId = orderId;
        event.priceTicks = priceTicks;
        event.quantity = quantity;
        event.type = type;
    }

    public long orderId(int index) { return events[index].orderId; }
    public long priceTicks(int index) { return events[index].priceTicks; }
    public long quantity(int index) { return events[index].quantity; }
    public byte type(int index) { return events[index].type; }
}
