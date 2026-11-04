package org.hft.experiments.eventstore;

public final class HeapPackedEventStore extends PackedEventStore {
    public HeapPackedEventStore(int capacity) { super(capacity, false); }
}
