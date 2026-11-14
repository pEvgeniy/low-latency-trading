package org.hft.experiments.eventstore;

public final class DirectEventStore extends PackedEventStore {
    public DirectEventStore(int capacity) { super(capacity, true); }
}
