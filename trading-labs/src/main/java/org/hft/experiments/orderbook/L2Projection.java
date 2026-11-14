package org.hft.experiments.orderbook;

import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;

/**
 * Detached analytics over an OrderBook snapshot (best prices first, FIFO within levels).
 * Use a full L3 snapshot for the full book; a depth-limited input projects only that depth.
 * Construction recomputes quantities from orders in O(P + N) time and O(P) extra space.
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

    private final BookSnapshot source;
    private final Snapshot snapshot;

    /** Source must be a valid OrderBook snapshot; arbitrary external snapshots are not validated. */
    public L2Projection(BookSnapshot source) {
        this.source = Objects.requireNonNull(source, "source");
        snapshot = new Snapshot(project(source.bids()), project(source.asks()));
    }

    /** O(1); values describe the captured source, not subsequent changes to the book. */
    public Snapshot snapshot() {
        return snapshot;
    }

    /**
     * Sum of remaining quantities strictly before this ID at its own price and side.
     * Head returns zero; unknown IDs (including non-positive IDs) return absence.
     * Better-priced levels are excluded. O(P + N) worst-case time, O(1) extra space.
     */
    public OptionalLong quantityAhead(long orderId) {
        OptionalLong bid = quantityAhead(source.bids(), orderId);
        return bid.isPresent() ? bid : quantityAhead(source.asks(), orderId);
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

    private static OptionalLong quantityAhead(List<BookSnapshot.Level> levels, long orderId) {
        for (BookSnapshot.Level level : levels) {
            long ahead = 0;
            for (Order order : level.orders()) {
                if (order.orderId() == orderId) return OptionalLong.of(ahead);
                ahead = Math.addExact(ahead, order.remainingQuantity());
            }
        }
        return OptionalLong.empty();
    }
}
