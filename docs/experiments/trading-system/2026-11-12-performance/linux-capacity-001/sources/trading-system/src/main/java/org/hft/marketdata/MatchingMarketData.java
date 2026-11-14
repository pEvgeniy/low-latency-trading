package org.hft.marketdata;

import org.hft.matching.MatchResult;
import org.hft.matching.MatchingEngineSnapshot;
import org.hft.matching.MatchingEvent;
import org.hft.matching.MatchingOrder;
import org.hft.orderbook.BookEvent;
import org.hft.orderbook.BookSnapshot;
import org.hft.orderbook.Order;
import org.hft.orderbook.Side;

import java.util.ArrayList;
import java.util.List;

/** Stateless exchange publication mapping; owns no reconstruction book, lifecycle or batch history. */
public final class MatchingMarketData {
    private MatchingMarketData() { }

    /** New aggressors are not public resting liquidity; only their eventual residual is added. */
    public static List<BookEvent> events(MatchResult batch) {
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
