package org.hft.experiments.orderbook;

import java.util.List;

/** Detached immutable L3 snapshot: bids descending, asks ascending, orders in FIFO order. */
public record BookSnapshot(List<Level> bids, List<Level> asks) {
    public BookSnapshot {
        bids = List.copyOf(bids);
        asks = List.copyOf(asks);
    }

    /** Side is determined by the containing bids/asks list; orders retain their full state. */
    public record Level(long priceTicks, long totalQuantity, List<Order> orders) {
        public Level {
            orders = List.copyOf(orders);
        }
    }
}
