package org.hft.orderbook;

import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;

/**
 * Detached analytics over an OrderBook snapshot (best prices first, FIFO within levels).
 * Use a full L3 snapshot for the full book; a depth-limited input projects only that depth.
 * Construction recomputes quantities from orders in O(P + N) time and O(P) space.
 * No live book references or mutation: immutable instances may be safely published to readers.
 * Capturing the source snapshot still belongs to the book's single-threaded owner.
 */
public final class L2Projection {
    public record Level(long priceTicks, long totalQuantity, int orderCount) { }

    /** Both sides are best-first and immutable; no order-level data is exposed here. */
    public record Snapshot(List<Level> bids, List<Level> asks) {
        public Snapshot {
            bids = List.copyOf(bids);
            asks = List.copyOf(asks);
        }

        public OptionalLong bestBid() {
            return bids.isEmpty() ? OptionalLong.empty() : OptionalLong.of(bids.getFirst().priceTicks());
        }

        public OptionalLong bestAsk() {
            return asks.isEmpty() ? OptionalLong.empty() : OptionalLong.of(asks.getFirst().priceTicks());
        }

        /** Ask minus bid: absent for a missing side, zero when locked, negative when crossed. */
        public OptionalLong spreadTicks() {
            return bids.isEmpty() || asks.isEmpty() ? OptionalLong.empty()
                    : OptionalLong.of(asks.getFirst().priceTicks() - bids.getFirst().priceTicks());
        }
    }

    private final Snapshot snapshot;

    /** Source must be a valid OrderBook snapshot; arbitrary external snapshots are not validated. */
    public L2Projection(BookSnapshot source) {
        Objects.requireNonNull(source, "source");
        snapshot = new Snapshot(project(source.bids()), project(source.asks()));
    }

    /** O(1); values describe the captured source, not subsequent changes to the book. */
    public Snapshot snapshot() {
        return snapshot;
    }

    private static List<Level> project(List<BookSnapshot.Level> levels) {
        return levels.stream().map(level -> {
            long quantity = 0;
            for (Order order : level.orders()) {
                quantity = Math.addExact(quantity, order.remainingQuantity());
            }
            return new Level(level.priceTicks(), quantity, level.orders().size());
        }).toList();
    }

}
