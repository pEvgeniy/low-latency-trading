package org.hft.simulation;

import org.hft.gateway.GatewayControl;
import org.hft.gateway.ReconciliationResult;
import org.hft.marketdata.itch.ItchSessionReceiver;
import org.hft.orderbook.BookSnapshot;
import org.hft.orderbook.L2Projection;
import org.hft.orders.OrderUpdate;
import org.hft.risk.OrderGateway;
import org.hft.risk.PreTradeRiskManager;
import org.hft.risk.RiskLimits;
import org.hft.strategy.MarketSnapshot;
import org.hft.strategy.QuoteManager;
import org.hft.strategy.StrategyParameters;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.LongSupplier;

/**
 * Client owns reconstruction, lifecycle, risk and accounting; no MatchingEngine reference.
 */
final class SimulatedTradingClient {
    final ItchSessionReceiver market;
    final PreTradeRiskManager risk;
    final GatewayControl gateway;
    final QuoteManager quotes;
    private final LongSupplier clock;
    private final NavigableMap<Long, OrderUpdate> received = new TreeMap<>();
    private final NavigableMap<Long, OrderUpdate> pending = new TreeMap<>();
    private long nextOwn = 1;
    private long marketReceived;
    long ignoredOldSession, duplicateReports;
    private String session = "SIM0000001";
    private boolean streamBlocked;
    private MarketSnapshot lastObservation;

    SimulatedTradingClient(OrderGateway wire, LongSupplier clock, int recoveryCapacity) {
        this(wire, clock, recoveryCapacity, 5, 10);
    }

    SimulatedTradingClient(OrderGateway wire, LongSupplier clock, int recoveryCapacity, long capacity, long rate) {
        this.clock = clock;
        market = new ItchSessionReceiver(new ItchSessionReceiver.Session(session, 7, 1), 1, recoveryCapacity, recoveryCapacity * 64L);
        market.installSnapshot(new ItchSessionReceiver.BootstrapSnapshot(session, 7, 1, 1, new BookSnapshot(List.of(), List.of())));
        var p = StrategyParameters.defaults();
        var budget = new RiskLimits.Budget(100, Long.MAX_VALUE, 100, Long.MAX_VALUE);
        risk = new PreTradeRiskManager(new RiskLimits(budget, Map.of("A", budget), Map.of("TEST", budget), p.maxMarketAgeNanos(), 10_000_000), wire, clock);
        risk.tradingReady(true);
        gateway = new GatewayControl(risk, clock, 32, capacity, rate);
        quotes = new QuoteManager("A", "TEST", risk, gateway, clock, p);
    }

    void market(SyntheticItch.Packet packet, ItchSessionReceiver.Feed feed) {
        if (!packet.session().equals(session)) {
            var before = market.view();
            try {
                market.onFeed(feed, packet.buffer());
                throw new IllegalStateException("foreign session accepted");
            } catch (IllegalArgumentException expected) {
                if (!before.equals(market.view())) throw new IllegalStateException("foreign session changed state");
                ignoredOldSession = Math.incrementExact(ignoredOldSession);
                return;
            }
        }
        try {
            market.onFeed(feed, packet.buffer());
        } catch (RuntimeException failure) {
            risk.tradingReady(false);
            gateway.onTransportDisconnected();
            throw failure;
        }
        // A current heartbeat confirms feed liveness even when visible liquidity is unchanged.
        // Old-session packets were rejected above and cannot refresh this timestamp.
        if (packet.count() != 0xffff) marketReceived = clock.getAsLong();
        risk.tradingReady(market.view().tradingReady());
        if (!market.view().tradingReady()) gateway.onTransportDisconnected();
    }

    void evaluate() {
        evaluate(null);
    }

    void evaluate(Runnable afterStrategy) {
        var l2 = new L2Projection(exogenousBook()).snapshot();
        if (l2.bestBid().isEmpty() || l2.bestAsk().isEmpty()) {
            risk.tradingReady(false);
            return;
        }
        // Only the reconstructed client book influences pricing or mark-to-market.
        var observation = new MarketSnapshot("TEST", l2.bestBid().getAsLong(), l2.bestAsk().getAsLong(), marketReceived, clock.getAsLong(), market.view().tradingReady());
        quotes.onMarket(observation, afterStrategy);
        lastObservation = observation;
    }

    /**
     * MarketSnapshot's existing contract is an EXOGENOUS market. Filter only exchange references
     * learned through client acknowledgements; never query the authoritative matching engine.
     * The complete reconstructed L3/L2 remains unchanged and is still used by the book oracle.
     */
    private BookSnapshot exogenousBook() {
        var own = new HashSet<Long>();
        for (var order : risk.orders())
            if (order.exchangeOrderId().startsWith("ME")) own.add(Long.parseLong(order.exchangeOrderId().substring(2)));
        var source = book();
        return new BookSnapshot(exclude(source.bids(), own), exclude(source.asks(), own));
    }

    private static List<BookSnapshot.Level> exclude(List<BookSnapshot.Level> source, Set<Long> own) {
        var levels = new ArrayList<BookSnapshot.Level>();
        for (var level : source) {
            var orders = level.orders().stream().filter(o -> !own.contains(o.orderId())).toList();
            long total = 0;
            for (var o : orders) total = Math.addExact(total, o.remainingQuantity());
            if (!orders.isEmpty()) levels.add(new BookSnapshot.Level(level.priceTicks(), total, orders));
        }
        return List.copyOf(levels);
    }

    void own(long sequence, OrderUpdate update) {
        var old = received.get(sequence);
        if (old != null) {
            verifyDuplicateOwnReport(sequence, old, update);
            return;
        }
        bufferOwnReport(sequence, update);
        if (!streamBlocked) applyContiguousOwnReports();
    }

    /** Runtime transport incident: retain ordered deliveries until authoritative reconciliation.
     * A disconnected/UNKNOWN lifecycle must not attempt normal report application while halted. */
    void pauseOwnReports() {
        streamBlocked = true;
    }

    private void verifyDuplicateOwnReport(long sequence, OrderUpdate previous, OrderUpdate update) {
        if (!previous.equals(update)) {
            gateway.onTransportDisconnected();
            throw new IllegalArgumentException("conflicting own delivery");
        }
        duplicateReports = Math.incrementExact(duplicateReports);
        // Exercise the REAL production dedup path as well as stream identity.
        if (!streamBlocked && sequence < nextOwn && update.kind() == OrderUpdate.Kind.FILL) quotes.onExecution(update);
    }

    private void bufferOwnReport(long sequence, OrderUpdate update) {
        received.put(sequence, update);
        pending.put(sequence, update);
        if (pending.size() > 4096) {
            gateway.onTransportDisconnected();
            throw new IllegalStateException("own recovery queue full");
        }
        if (sequence > nextOwn) {
            streamBlocked = true;
            gateway.onTransportDisconnected();
        }
    }

    private void applyContiguousOwnReports() {
        while (pending.containsKey(nextOwn)) {
            quotes.onExecution(pending.remove(nextOwn));
            nextOwn = Math.incrementExact(nextOwn);
        }
    }

    boolean reconcile(ReconciliationResult result, List<SimulatedExchange.OwnDelivery> archive, long horizon) {
        var fills = archive.stream().map(SimulatedExchange.OwnDelivery::update).filter(u -> u.kind() == OrderUpdate.Kind.FILL).toList();
        if (!quotes.onReconciliationCompleted(result, fills)) return false;
        for (var d : archive) received.put(d.sequence(), d.update());
        pending.clear();
        nextOwn = horizon;
        streamBlocked = false;
        return true;
    }

    void rollover(String newSession, int locate, BookSnapshot snapshot) {
        risk.tradingReady(false);
        gateway.onTransportDisconnected();
        market.beginSession(new ItchSessionReceiver.Session(newSession, locate, 1), 1);
        session = newSession;
        market.installSnapshot(new ItchSessionReceiver.BootstrapSnapshot(newSession, locate, 1, 1, snapshot));
        marketReceived = clock.getAsLong();
        risk.tradingReady(market.view().tradingReady());
    }

    BookSnapshot book() {
        return market.view().active().orElseThrow().l3();
    }

    Optional<MarketSnapshot> lastObservation() {
        return Optional.ofNullable(lastObservation);
    }
}
