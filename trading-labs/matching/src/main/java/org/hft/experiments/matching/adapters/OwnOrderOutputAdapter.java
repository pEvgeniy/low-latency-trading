package org.hft.experiments.matching.adapters;

import org.hft.experiments.fix.ExecutionJournal;
import org.hft.experiments.fix.OrderCommand;
import org.hft.experiments.fix.OrderLifecycleTracker;
import org.hft.experiments.fix.OrderUpdate;
import org.hft.experiments.fix.OwnOrder;
import org.hft.experiments.matching.MatchResult;
import org.hft.experiments.matching.MatchingEvent;
import org.hft.experiments.matching.MatchingOrder;

import java.math.BigDecimal;
import java.util.List;

/** One participant, one symbol, one owner. Internal ticks map exactly to integer currency units in this lab.
 * This in-memory adapter records the successful originating command immediately before its confirmation;
 * it is not a real client gateway or a FIX/OUCH protocol ordering claim.
 */
public final class OwnOrderOutputAdapter {
    private final String participant, symbol;
    private final BatchHistory history = new BatchHistory();
    private OrderLifecycleTracker tracker = new OrderLifecycleTracker();
    public OwnOrderOutputAdapter(String participant, String symbol) {
        this.participant = java.util.Objects.requireNonNull(participant); this.symbol = java.util.Objects.requireNonNull(symbol);
    }
    public boolean onResult(MatchResult batch) {
        if (!symbol.equals(batch.symbol())) throw new IllegalArgumentException("matching symbol mismatch");
        if (!history.validate(batch)) return false;
        var candidate = tracker.copy();
        for (var event : batch.events()) {
            switch (event) {
                case MatchingEvent.Accepted accepted -> {
                    var o = accepted.order(); if (!mine(o)) break;
                    candidate.on(new OrderCommand.New(o.rootRequestId(), symbol, side(o.side()), o.totalQuantity(), price(o.priceTicks())));
                    candidate.on(update(event.eventId(), "A", OrderUpdate.Kind.ACCEPTED, o, "", o.totalQuantity(), o.priceTicks()));
                    verify(candidate, o);
                }
                case MatchingEvent.Rested ignored -> { }
                case MatchingEvent.Traded traded -> {
                    for (var o : List.of(traded.restingAfter(), traded.aggressorAfter())) if (mine(o)) {
                        candidate.on(update(event.eventId(), "F", OrderUpdate.Kind.FILL, o, "", traded.trade().quantity(), traded.trade().priceTicks()));
                        verify(candidate, o);
                    }
                }
                case MatchingEvent.Canceled canceled -> {
                    var o = canceled.after(); if (!mine(o)) break;
                    candidate.on(new OrderCommand.Cancel(canceled.command().requestId(), o.rootRequestId()));
                    candidate.on(update(event.eventId(), "C", OrderUpdate.Kind.REDUCED, o, "", canceled.before().remainingQuantity(), 0));
                    verify(candidate, o);
                }
                case MatchingEvent.Replaced replaced -> {
                    var o = replaced.after(); if (!mine(o)) break;
                    candidate.on(new OrderCommand.Replace(replaced.command().requestId(), o.rootRequestId(), o.totalQuantity(), price(o.priceTicks())));
                    candidate.on(update(event.eventId(), "R", OrderUpdate.Kind.REPLACED, o, replaced.before().clientRequestId(), o.remainingQuantity(), o.priceTicks()));
                    verify(candidate, o);
                }
            }
        }
        tracker = candidate; history.commit(batch);
        return true;
    }
    private boolean mine(MatchingOrder order) { return participant.equals(order.participant()); }
    private OrderUpdate update(long event, String kind, OrderUpdate.Kind type, MatchingOrder o, String orig, long qty, long ticks) {
        return new OrderUpdate("ME-" + event + "-" + kind + "-" + o.orderId(), type, o.clientRequestId(), orig,
                "ME" + o.orderId(), symbol, side(o.side()), qty, price(ticks), false);
    }
    private static BigDecimal price(long ticks) { return BigDecimal.valueOf(ticks); }
    private static OwnOrder.Side side(MatchingOrder.Side side) { return side == MatchingOrder.Side.BUY ? OwnOrder.Side.BUY : OwnOrder.Side.SELL; }
    private static void verify(OrderLifecycleTracker tracker, MatchingOrder order) {
        var own = tracker.order(order.rootRequestId());
        var expected = order.remainingQuantity() > 0 ? order.cumQuantity() == 0 ? OwnOrder.Status.NEW : OwnOrder.Status.PARTIALLY_FILLED
                : order.cumQuantity() == order.totalQuantity() ? OwnOrder.Status.FILLED : OwnOrder.Status.CANCELED;
        if (own.cumQty() != order.cumQuantity() || own.leavesQty() != order.remainingQuantity() || own.orderQty() != order.totalQuantity()
                || !own.price().equals(price(order.priceTicks()).stripTrailingZeros()) || own.status() != expected
                || !own.acceptedClOrdId().equals(order.clientRequestId())) throw new IllegalArgumentException("matching/own-order state mismatch");
    }
    public OrderLifecycleTracker.View view() { return tracker.view(); }
    public OwnOrder order(String rootRequestId) { return tracker.order(rootRequestId); }
    public List<ExecutionJournal.Entry> journal() { return tracker.journal(); }
}
