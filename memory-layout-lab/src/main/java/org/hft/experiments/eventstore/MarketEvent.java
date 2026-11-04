package org.hft.experiments.eventstore;

/** Mutable, preallocated lab specimen; never exposed by the store. */
final class MarketEvent {
    long orderId;
    long priceTicks;
    long quantity;
    byte type;
}
