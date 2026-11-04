package org.hft.experiments.eventstore;

/** Fixed capacity, zero-initialized raw storage. All primitive values are legal.
 * Single-thread confined; no concurrent access or publication guarantees.
 * Valid accesses are O(1), allocation-free; invalid indices fail before mutation.
 */
public interface EventStore {
    void put(int index, long orderId, long priceTicks, long quantity, byte type);
    long orderId(int index);
    long priceTicks(int index);
    long quantity(int index);
    byte type(int index);
}
