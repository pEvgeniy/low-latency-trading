package org.hft.experiments.matching;

import java.util.List;

/** Full immutable active state: bids descending, asks ascending; every level in FIFO order. */
public record MatchingEngineSnapshot(String symbol, List<Level> bids, List<Level> asks) {
    public record Level(long priceTicks, long totalQuantity, List<MatchingOrder> orders) {
        public Level { orders = List.copyOf(orders); }
    }
    public MatchingEngineSnapshot { bids = List.copyOf(bids); asks = List.copyOf(asks); }
}
