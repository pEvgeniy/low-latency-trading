package org.hft.simulation;

import org.hft.orders.*;
import org.hft.matching.*;
import org.hft.marketdata.MatchingMarketData;
import java.math.BigDecimal;
import java.util.*;
import java.util.function.Consumer;

/** Exchange-owned state only. Routing metadata is not a second client lifecycle tracker. */
public final class SimulatedExchange {
    public record OwnDelivery(long sequence, OrderUpdate update) { }
    public record Execution(long tradeId, long orderId, MatchingOrder.Side side, long quantity, long priceTicks) { }
    public record Publication(long batchId, List<SyntheticItch.Packet> market, List<OwnDelivery> own) {
        public Publication { market = List.copyOf(market); own = List.copyOf(own); }
    }
    final MatchingEngine engine;
    private final Map<String, MatchingOrder> ownOrders = new TreeMap<>();
    private final Map<String, OrderCommand> requests = new HashMap<>();
    private final Map<String, Publication> responses = new HashMap<>();
    private final Map<Long, Publication> publications = new TreeMap<>();
    private final List<MatchingEvent.Traded> trades = new ArrayList<>();
    private final List<Execution> executions = new ArrayList<>();
    private final List<OwnDelivery> ownArchive = new ArrayList<>();
    private final NavigableMap<Long, SyntheticItch.Packet> marketArchive = new TreeMap<>();
    private final Consumer<Publication> sink;
    private long orderId = 1_000_000, ownSequence, marketSequence = 1;
    private String session = "SIM0000001";
    private int locate = 7;

    SimulatedExchange(AllocationPolicy policy, Consumer<Publication> sink) {
        engine = new MatchingEngine("TEST", policy);
        this.sink = sink;
    }

    void external(MatchingCommand command) {
        publish(engine.apply(command));
    }

    void receive(OrderCommand command) {
        var old = requests.get(command.requestId());
        if (old != null) {
            if (!old.equals(command)) throw new IllegalArgumentException("conflicting retransmission");
            sink.accept(responses.get(command.requestId()));
            return;
        }
        requests.put(command.requestId(), command);
        Publication result = switch (command) {
            case OrderCommand.New order -> receiveNewOrder(order);
            case OrderCommand.Cancel cancel -> receiveCancel(cancel);
            case OrderCommand.Replace replace -> receiveReplace(replace);
        };
        responses.put(command.requestId(), result);
    }

    private Publication receiveNewOrder(OrderCommand.New order) {
        orderId = Math.incrementExact(orderId);
        return publish(engine.apply(new MatchingCommand.NewOrder(order.requestId(), orderId, "MM",
                side(order.side()), order.price().longValueExact(), order.quantity())));
    }

    private Publication receiveCancel(OrderCommand.Cancel cancel) {
        var current = Objects.requireNonNull(ownOrders.get(cancel.rootId()), "cancel before new receipt");
        if (current.remainingQuantity() > 0)
            return publish(engine.apply(new MatchingCommand.CancelOrder(cancel.requestId(), current.orderId(), "MM")));
        return publishCancelRejected(cancel, current);
    }

    private Publication publishCancelRejected(OrderCommand.Cancel cancel, MatchingOrder current) {
        var report = new OrderUpdate("CR-" + cancel.requestId(), OrderUpdate.Kind.CANCEL_REJECTED,
                cancel.requestId(), current.clientRequestId(), "ME" + current.orderId(), "TEST",
                side(current.side()), 0, BigDecimal.ZERO, false);
        var publication = new Publication(-ownSequence - 1, List.of(), List.of(archiveOwnUpdate(report)));
        sink.accept(publication);
        return publication;
    }

    private Publication receiveReplace(OrderCommand.Replace replace) {
        var current = ownOrders.get(replace.rootId());
        return publish(engine.apply(new MatchingCommand.ReplaceOrder(replace.requestId(), current.orderId(), "MM",
                replace.price().longValueExact(), replace.quantity())));
    }
    private Publication publish(MatchResult result) {
        // Engine has ALREADY atomically committed its immutable outbox. Retain the exact publication
        // before any delivery admission; a failed sink leaves the engine batch available for diagnosis/retry.
        var publication = buildPublication(result);
        publications.put(result.batchId(), publication);
        engine.publishNext(batch -> {
            if (batch.batchId() != result.batchId()) throw new IllegalStateException("outbox boundary");
            sink.accept(publication);
        });
        return publication;
    }
    private Publication buildPublication(MatchResult result) {
        var market = encodeAndArchiveMarketData(result);
        var own = collectOwnReports(result);
        return new Publication(result.batchId(), market, own);
    }

    private List<SyntheticItch.Packet> encodeAndArchiveMarketData(MatchResult result) {
        var market = new ArrayList<SyntheticItch.Packet>();
        for (var event : MatchingMarketData.events(result)) {
            var packet = SyntheticItch.packet(session, marketSequence, SyntheticItch.encode(event, locate, marketSequence));
            marketSequence = Math.incrementExact(marketSequence);
            market.add(packet);
            marketArchive.put(packet.sequence(), packet);
        }
        return market;
    }

    private List<OwnDelivery> collectOwnReports(MatchResult result) {
        var own = new ArrayList<OwnDelivery>();
        for (var event : result.events()) {
            switch (event) {
                case MatchingEvent.Accepted accepted -> {
                    rememberOwnOrder(accepted.order());
                    if (isOwnOrder(accepted.order())) own.add(archiveOwnUpdate(executionUpdate(accepted.eventId(), "A",
                            OrderUpdate.Kind.ACCEPTED, accepted.order(), "", accepted.order().totalQuantity(), accepted.order().priceTicks())));
                }
                case MatchingEvent.Rested rested -> rememberOwnOrder(rested.order());
                case MatchingEvent.Traded traded -> recordTradeAndOwnFills(traded, own);
                case MatchingEvent.Canceled canceled -> {
                    rememberOwnOrder(canceled.after());
                    if (isOwnOrder(canceled.after())) own.add(archiveOwnUpdate(executionUpdate(canceled.eventId(), "C",
                            OrderUpdate.Kind.REDUCED, canceled.after(), "", canceled.before().remainingQuantity(), 0)));
                }
                case MatchingEvent.Replaced replaced -> {
                    rememberOwnOrder(replaced.after());
                    if (isOwnOrder(replaced.after())) own.add(archiveOwnUpdate(executionUpdate(replaced.eventId(), "R",
                            OrderUpdate.Kind.REPLACED, replaced.after(), replaced.before().clientRequestId(),
                            replaced.after().remainingQuantity(), replaced.after().priceTicks())));
                }
            }
        }
        return own;
    }

    private void recordTradeAndOwnFills(MatchingEvent.Traded traded, List<OwnDelivery> own) {
        trades.add(traded);
        for (var order : List.of(traded.restingAfter(), traded.aggressorAfter())) {
            rememberOwnOrder(order);
            if (isOwnOrder(order)) {
                executions.add(new Execution(traded.trade().tradeId(), order.orderId(), order.side(),
                        traded.trade().quantity(), traded.trade().priceTicks()));
                own.add(archiveOwnUpdate(executionUpdate(traded.eventId(), "F", OrderUpdate.Kind.FILL, order, "",
                        traded.trade().quantity(), traded.trade().priceTicks())));
            }
        }
    }

    private OwnDelivery archiveOwnUpdate(OrderUpdate update) {
        ownSequence = Math.incrementExact(ownSequence);
        var delivery = new OwnDelivery(ownSequence, update);
        ownArchive.add(delivery);
        return delivery;
    }

    private void rememberOwnOrder(MatchingOrder order) {
        if (isOwnOrder(order)) ownOrders.put(order.rootRequestId(), order);
    }

    private static boolean isOwnOrder(MatchingOrder order) {
        return order.participant().equals("MM");
    }

    private static OrderUpdate executionUpdate(long eventId, String eventCode, OrderUpdate.Kind type, MatchingOrder order,
                                               String originalRequestId, long quantity, long priceTicks) {
        return new OrderUpdate("ME-" + eventId + "-" + eventCode + "-" + order.orderId(), type, order.clientRequestId(), originalRequestId,
                "ME" + order.orderId(), "TEST", side(order.side()), quantity, BigDecimal.valueOf(priceTicks), false);
    }

    private static MatchingOrder.Side side(OwnOrder.Side s) { return s == OwnOrder.Side.BUY ? MatchingOrder.Side.BUY : MatchingOrder.Side.SELL; }
    private static OwnOrder.Side side(MatchingOrder.Side s) { return s == MatchingOrder.Side.BUY ? OwnOrder.Side.BUY : OwnOrder.Side.SELL; }
    List<ExecutionJournal.Reconciliation> authority() {
        return ownOrders.values().stream().map(o -> new ExecutionJournal.Reconciliation(o.rootRequestId(), o.clientRequestId(), "ME" + o.orderId(),
                o.remainingQuantity() > 0 ? o.cumQuantity() == 0 ? OwnOrder.Status.NEW : OwnOrder.Status.PARTIALLY_FILLED
                        : o.cumQuantity() == o.totalQuantity() ? OwnOrder.Status.FILLED : OwnOrder.Status.CANCELED,
                o.totalQuantity(), o.cumQuantity(), o.remainingQuantity(), BigDecimal.valueOf(o.priceTicks()))).toList();
    }
    List<MatchingOrder> ownOrders() { return List.copyOf(ownOrders.values()); }
    List<Execution> executions() { return List.copyOf(executions); }
    List<MatchingEvent.Traded> trades() { return List.copyOf(trades); }
    List<OwnDelivery> ownArchive() { return List.copyOf(ownArchive); }
    SyntheticItch.Packet heartbeat() { return SyntheticItch.packet(session, marketSequence, null); }
    List<SyntheticItch.Packet> replay(long first, int count) { return List.copyOf(marketArchive.subMap(first, true, Math.addExact(first, count), false).values()); }
    String session() { return session; }
    int locate() { return locate; }
    long nextOwnSequence() { return Math.incrementExact(ownSequence); }
    SyntheticItch.Packet endSession() { return SyntheticItch.end(session, marketSequence); }
    void nextSession() { session = "SIM0000002"; locate = 8; marketSequence = 1; marketArchive.clear(); }
}
