package org.hft.experiments.matching.adapters;

import org.hft.experiments.matching.MatchResult;
import org.hft.experiments.matching.MatchingEngineSnapshot;
import org.hft.experiments.matching.MatchingEvent;
import org.hft.experiments.matching.MatchingOrder;
import org.hft.experiments.orderbook.BookEvent;
import org.hft.experiments.orderbook.BookSnapshot;
import org.hft.experiments.orderbook.L2Projection;
import org.hft.experiments.orderbook.Order;
import org.hft.experiments.orderbook.OrderBook;
import org.hft.experiments.orderbook.Side;

import java.util.ArrayList;
import java.util.List;

/** Synthetic public-resting stream into the UNMODIFIED reconstruction book. One application owner. */
public final class MarketDataOutputAdapter {
    private final String symbol;
    private final BatchHistory history = new BatchHistory();
    private OrderBook book = new OrderBook();
    public MarketDataOutputAdapter(String symbol) { this.symbol = java.util.Objects.requireNonNull(symbol); }
    public boolean onResult(MatchResult batch) {
        if (!symbol.equals(batch.symbol())) throw new IllegalArgumentException("matching symbol mismatch");
        if (!history.validate(batch)) return false;
        var candidate = new OrderBook();
        var snapshot = snapshot();
        for (var levels : List.of(snapshot.bids(), snapshot.asks())) for (var level : levels) for (var order : level.orders()) {
            candidate.apply(new BookEvent.Add(order.orderId(), order.side(), order.priceTicks(), order.remainingQuantity()));
        }
        for (var event : events(batch)) candidate.apply(event);
        book = candidate; history.commit(batch);
        return true;
    }
    /** New aggressors are not public resting liquidity; only their eventual residual is added. */
    public List<BookEvent> events(MatchResult batch) {
        var result = new ArrayList<BookEvent>();
        for (var event : batch.events()) {
            switch (event) {
                case MatchingEvent.Accepted ignored -> { }
                case MatchingEvent.Rested rested -> {
                    var o = rested.order(); result.add(new BookEvent.Add(o.orderId(), side(o.side()), o.priceTicks(), o.remainingQuantity()));
                }
                case MatchingEvent.Traded traded -> result.add(new BookEvent.Execute(traded.trade().restingOrderId(), traded.trade().quantity()));
                case MatchingEvent.Canceled canceled -> result.add(new BookEvent.Delete(canceled.before().orderId()));
                case MatchingEvent.Replaced replaced -> {
                    if (!replaced.priorityRetained()) result.add(new BookEvent.Delete(replaced.before().orderId()));
                    else {
                        long decrement = replaced.before().remainingQuantity() - replaced.after().remainingQuantity();
                        if (decrement > 0) result.add(new BookEvent.CancelPartial(replaced.before().orderId(), decrement));
                    }
                }
            }
        }
        return List.copyOf(result);
    }
    public BookSnapshot snapshot() { return book.snapshot(Integer.MAX_VALUE); }
    public L2Projection.Snapshot l2() { return new L2Projection(snapshot()).snapshot(); }
    /** Exact interoperability projection, without using the reconstruction book to perform matching. */
    public static BookSnapshot project(MatchingEngineSnapshot snapshot) {
        return new BookSnapshot(project(snapshot.bids()), project(snapshot.asks()));
    }
    private static List<BookSnapshot.Level> project(List<MatchingEngineSnapshot.Level> levels) {
        return levels.stream().map(l -> new BookSnapshot.Level(l.priceTicks(), l.totalQuantity(), l.orders().stream()
                .map(o -> new Order(o.orderId(), side(o.side()), o.priceTicks(), o.remainingQuantity())).toList())).toList();
    }
    private static Side side(MatchingOrder.Side side) { return side == MatchingOrder.Side.BUY ? Side.BUY : Side.SELL; }
}
