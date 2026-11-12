package org.hft.experiments.strategy;

import org.hft.experiments.fix.OrderCommand;
import org.hft.experiments.fix.OrderUpdate;
import org.hft.experiments.fix.OwnOrder;
import org.hft.experiments.gateway.GatewayControl;
import org.hft.experiments.gateway.KillReason;
import org.hft.experiments.matching.*;
import org.hft.experiments.matching.adapters.MarketDataOutputAdapter;
import org.hft.experiments.risk.OrderGateway;
import org.hft.experiments.risk.RiskReservation;

import java.math.BigDecimal;
import java.util.*;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Bounded synchronous mock send boundary; exchange receipt/ack is an explicit later simulation step.
 * All executions originate in MatchingEngine. No callbacks into risk while submit holds its monitor.
 */
public final class MatchingExchange implements OrderGateway {
    private final MatchingEngine engine;
    private final MarketDataOutputAdapter md;
    private final Supplier<MarketSnapshot> market;
    private final LongSupplier clock;
    private final long maxAge;
    private final ArrayDeque<OrderCommand> wire = new ArrayDeque<>();
    private final List<OrderCommand> attempts = new ArrayList<>();
    private final List<OrderUpdate> reports = new ArrayList<>();
    private final List<OrderUpdate> heldReports = new ArrayList<>();
    private boolean holding;
    private final List<MatchResult> results = new ArrayList<>();
    private final Map<String, MatchingOrder> authority = new TreeMap<>();
    private QuoteManager manager;
    private GatewayControl control;
    private Outcome nextOutcome = Outcome.SENT;
    private long nextOrderId, externalRequest;

    public MatchingExchange(String symbol, AllocationPolicy policy, Supplier<MarketSnapshot> market, LongSupplier clock, long maxAge) {
        engine = new MatchingEngine(symbol, policy); md = new MarketDataOutputAdapter(symbol);
        this.market = Objects.requireNonNull(market); this.clock = Objects.requireNonNull(clock); this.maxAge = maxAge;
        if (maxAge < 0) throw new IllegalArgumentException("max market age");
    }
    public void bind(QuoteManager manager, GatewayControl control) {
        if (this.manager != null) throw new IllegalStateException("already bound");
        this.manager = Objects.requireNonNull(manager); this.control = Objects.requireNonNull(control);
    }
    public void nextOutcome(Outcome outcome) { nextOutcome = Objects.requireNonNull(outcome); }
    @Override public Outcome submit(RiskReservation reservation) {
        reservation.verifyDispatch();
        var command = reservation.command(); attempts.add(command);
        if (wire.size() >= 1024) return Outcome.DEFINITELY_NOT_SENT;
        if (command instanceof OrderCommand.Replace) return Outcome.DEFINITELY_NOT_SENT;
        if (command instanceof OrderCommand.New n) {
            var m = market.get(); long now = clock.getAsLong();
            if (m == null || !m.tradingReady() || now < m.receivedNanos() || now - m.receivedNanos() > maxAge
                    || !n.symbol().equals(m.symbol()) || (n.side() == OwnOrder.Side.BUY ? n.price().longValueExact() >= m.bestAskTicks() : n.price().longValueExact() <= m.bestBidTicks()))
                return Outcome.DEFINITELY_NOT_SENT;
        }
        var outcome = nextOutcome; nextOutcome = Outcome.SENT;
        // UNKNOWN deliberately models "may have reached the exchange", not a safe rejection.
        if (outcome != Outcome.DEFINITELY_NOT_SENT) wire.addLast(command);
        return outcome;
    }

    public boolean receiveNext() {
        var command = wire.pollFirst(); if (command == null) return false;
        receive(command); return true;
    }
    /** Deterministic independent-order delay fixture; callers must preserve each order's own chain. */
    public boolean receiveLast() {
        var command = wire.pollLast(); if (command == null) return false;
        receive(command); return true;
    }
    private void receive(OrderCommand command) {
        if (command instanceof OrderCommand.New n) {
            long id = nextId();
            publish(engine.submit(new MatchingCommand.NewOrder(n.requestId(), id, "MM", side(n.side()), n.price().longValueExact(), n.quantity())));
        } else {
            var cancel = (OrderCommand.Cancel) command; var current = authority.get(cancel.rootId());
            if (current == null) throw new IllegalStateException("cancel before New receipt");
            if (current.remainingQuantity() == 0) {
                // A full fill may race a previously dispatched cancel. Resolve pending cancel without undoing fill.
                var update = new OrderUpdate("CR-" + cancel.requestId(), OrderUpdate.Kind.CANCEL_REJECTED,
                        cancel.requestId(), current.clientRequestId(), "ME" + current.orderId(), market.get().symbol(), ownSide(current.side()), 0, BigDecimal.ZERO, false);
                deliver(update);
            } else publish(engine.cancel(new MatchingCommand.CancelOrder(cancel.requestId(), current.orderId(), "MM")));
        }
    }
    public void receiveAll() { while (receiveNext()) { /* explicit exchange receipt */ } }

    /** External aggressor is a real limit command. Any unfilled residual is explicitly canceled. */
    public MatchResult aggress(MatchingOrder.Side side, long price, long quantity) {
        String request = "EXT" + (externalRequest = Math.incrementExact(externalRequest)); long id = nextId();
        var result = engine.submit(new MatchingCommand.NewOrder(request, id, "EXT", side, price, quantity)); publish(result);
        if (result.order().remainingQuantity() > 0) publish(engine.cancel(new MatchingCommand.CancelOrder(request + "C", id, "EXT")));
        return result;
    }
    private long nextId() { return nextOrderId = Math.incrementExact(nextOrderId); }
    private void publish(MatchResult result) {
        results.add(result);
        try {
            engine.publishNext(batch -> {
                md.onResult(batch);
                for (var event : batch.events()) {
                    switch (event) {
                        case MatchingEvent.Accepted a -> {
                            remember(a.order());
                            if (mine(a.order())) deliver(update(a.eventId(), "A", OrderUpdate.Kind.ACCEPTED, a.order(), a.order().totalQuantity(), a.order().priceTicks()));
                        }
                        case MatchingEvent.Traded t -> {
                            for (var o : List.of(t.restingAfter(), t.aggressorAfter())) {
                                remember(o);
                                if (mine(o)) deliver(update(t.eventId(), "F", OrderUpdate.Kind.FILL, o, t.trade().quantity(), t.trade().priceTicks()));
                            }
                        }
                        case MatchingEvent.Canceled c -> {
                            remember(c.after());
                            if (mine(c.after())) deliver(update(c.eventId(), "C", OrderUpdate.Kind.REDUCED, c.after(), c.before().remainingQuantity(), 0));
                        }
                        case MatchingEvent.Rested r -> remember(r.order());
                        case MatchingEvent.Replaced ignored -> throw new IllegalStateException("strategy uses Cancel/Ack/New");
                    }
                }
            });
        } catch (RuntimeException failure) { control.activateKillSwitch(KillReason.PROTOCOL); throw failure; }
    }
    private void remember(MatchingOrder order) { if (mine(order)) authority.put(order.rootRequestId(), order); }
    private static boolean mine(MatchingOrder order) { return order.participant().equals("MM"); }
    private void deliver(OrderUpdate update) {
        if (holding) heldReports.add(update);
        else if (manager.onExecution(update)) reports.add(update);
    }
    public void holdReports() { holding = true; }
    public List<OrderUpdate> recoveredExecutions() { return heldReports.stream().filter(r -> r.kind() == OrderUpdate.Kind.FILL).toList(); }
    public void resumeReportsAfterReconciliation() {
        if (!control.status().reconciled()) throw new IllegalStateException("authority required before resuming reports");
        reports.addAll(heldReports); heldReports.clear(); holding = false;
    }
    private OrderUpdate update(long event, String kind, OrderUpdate.Kind type, MatchingOrder o, long qty, long ticks) {
        return new OrderUpdate("ME-" + event + "-" + kind + "-" + o.orderId(), type, o.clientRequestId(), "", "ME" + o.orderId(),
                market.get().symbol(), ownSide(o.side()), qty, BigDecimal.valueOf(ticks), false);
    }
    private static MatchingOrder.Side side(OwnOrder.Side side) { return side == OwnOrder.Side.BUY ? MatchingOrder.Side.BUY : MatchingOrder.Side.SELL; }
    private static OwnOrder.Side ownSide(MatchingOrder.Side side) { return side == MatchingOrder.Side.BUY ? OwnOrder.Side.BUY : OwnOrder.Side.SELL; }
    public List<org.hft.experiments.fix.ExecutionJournal.Reconciliation> authority() {
        return authority.values().stream().map(o -> new org.hft.experiments.fix.ExecutionJournal.Reconciliation(o.rootRequestId(), o.clientRequestId(), "ME" + o.orderId(),
                o.remainingQuantity() > 0 ? o.cumQuantity() == 0 ? OwnOrder.Status.NEW : OwnOrder.Status.PARTIALLY_FILLED
                        : o.cumQuantity() == o.totalQuantity() ? OwnOrder.Status.FILLED : OwnOrder.Status.CANCELED,
                o.totalQuantity(), o.cumQuantity(), o.remainingQuantity(), BigDecimal.valueOf(o.priceTicks()))).toList();
    }
    public MatchingEngineSnapshot book() { return engine.snapshot(); }
    public org.hft.experiments.orderbook.BookSnapshot reconstructed() { return md.snapshot(); }
    public List<OrderCommand> attempts() { return List.copyOf(attempts); }
    public List<OrderUpdate> reports() { return List.copyOf(reports); }
    public List<MatchResult> results() { return List.copyOf(results); }
    public int inFlight() { return wire.size(); }
}
