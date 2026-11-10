package org.hft.experiments.pipeline;

import org.hft.concurrent.SpscRingBuffer;

/**
 * One receiver and one book worker. Ready publishes payloads, free returns ownership.
 * A ready.poll releases its queue cell BEFORE book processing, so payload slots must
 * be recycled separately. Each release/acquire also publishes the associated array access.
 */
final class EventHandoff {
    record Delivery(L3Codec.Event event, String rejection) {
    }

    private final SpscRingBuffer ready;
    private final SpscRingBuffer free;
    private final Delivery[] slots;
    private final SpscRingBuffer.Message freeMessage = new SpscRingBuffer.Message();
    private final SpscRingBuffer.Message readyMessage = new SpscRingBuffer.Message();

    EventHandoff(int capacity) {
        ready = new SpscRingBuffer(capacity);
        free = new SpscRingBuffer(capacity);
        slots = new Delivery[capacity];
        // Initialized before Thread.start(); afterwards only the book worker offers to free.
        for (int slot = 0; slot < capacity; slot++) free.offer(slot, 0);
    }

    boolean offer(Delivery event) {
        if (!free.poll(freeMessage)) return false;
        int slot = (int) freeMessage.bid();
        slots[slot] = event;
        if (!ready.offer(slot, 0)) throw new IllegalStateException("Ready/free ownership broken");
        return true;
    }

    boolean poll(BookReconstructor book) {
        if (!ready.poll(readyMessage)) return false;
        int slot = (int) readyMessage.bid();
        Delivery delivery = slots[slot];
        if (delivery.rejection() == null) book.onEvent(delivery.event());
        else book.reject(delivery.rejection());
        slots[slot] = null;
        if (!free.offer(slot, 0)) throw new IllegalStateException("Free/ready ownership broken");
        return true;
    }
}
