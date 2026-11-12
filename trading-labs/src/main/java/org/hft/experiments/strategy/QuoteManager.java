package org.hft.experiments.strategy;

import org.hft.experiments.fix.OrderCommand;
import org.hft.experiments.fix.OrderUpdate;
import org.hft.experiments.fix.OwnOrder;
import org.hft.experiments.gateway.*;
import org.hft.experiments.risk.PreTradeRiskManager;
import org.hft.experiments.risk.RiskSnapshot;

import java.math.BigDecimal;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;

/** Single-owner orchestration over a dedicated, initially empty risk account/symbol.
 * Desired quotes are NOT exchange state. Slot ownership lasts through queued/pending/unknown requests.
 */
public final class QuoteManager {
    private final String account, symbol;
    private final PreTradeRiskManager risk;
    private final GatewayControl gateway;
    private final LongSupplier clock;
    private final StrategyParameters parameters;
    private final MarketMakingStrategy strategy = new InventoryAwareStrategy();
    private final EnumMap<OwnOrder.Side, String> roots = new EnumMap<>(OwnOrder.Side.class);
    private StrategyLedger ledger = new StrategyLedger();
    private MarketSnapshot market;
    private QuoteDecision desired = new QuoteDecision(Optional.empty(), Optional.empty(), QuoteDecision.Reason.NOT_READY);
    private long nextId, updates, rejects, cancels;

    public QuoteManager(String account, String symbol, PreTradeRiskManager risk, GatewayControl gateway,
                        LongSupplier clock, StrategyParameters parameters) {
        this.account = Objects.requireNonNull(account); this.symbol = Objects.requireNonNull(symbol);
        this.risk = Objects.requireNonNull(risk); this.gateway = Objects.requireNonNull(gateway);
        this.clock = Objects.requireNonNull(clock); this.parameters = Objects.requireNonNull(parameters);
        if (account.isBlank() || symbol.isBlank() || !risk.orders().isEmpty()
                || risk.snapshot().positions().values().stream().anyMatch(p -> p.position() != 0))
            throw new IllegalArgumentException("dedicated zero-initial-state strategy account required");
    }

    public void onMarket(MarketSnapshot observation) {
        try {
            if (!symbol.equals(observation.symbol())) throw new IllegalArgumentException("strategy symbol");
            if (market != null && observation.receivedNanos() < market.receivedNanos()) throw new IllegalArgumentException("out-of-order market snapshot");
            var current = new MarketSnapshot(symbol, observation.bestBidTicks(), observation.bestAskTicks(), observation.receivedNanos(), clock.getAsLong(), observation.tradingReady());
            var candidate = ledger.copy(); candidate.market(current.midHalfTicks());
            risk.marketData(symbol, new PreTradeRiskManager.MarketData(Math.multiplyExact(current.bestBidTicks(), PreTradeRiskManager.MONEY_SCALE),
                    Math.multiplyExact(current.bestAskTicks(), PreTradeRiskManager.MONEY_SCALE), current.receivedNanos(), current.tradingReady()));
            market = current; ledger = candidate; refresh();
        } catch (RuntimeException failure) { gateway.activateKillSwitch(KillReason.PROTOCOL); throw failure; }
    }

    public void onTimer() {
        try { if (market != null) refresh(); }
        catch (RuntimeException failure) { gateway.activateKillSwitch(KillReason.PROTOCOL); throw failure; }
    }
    private void refresh() {
        var current = new MarketSnapshot(symbol, market.bestBidTicks(), market.bestAskTicks(), market.receivedNanos(), clock.getAsLong(), market.tradingReady());
        var inventory = inventory();
        desired = strategy.evaluate(current, inventory, parameters);
        if (!gateway.status().tradingReady()) desired = new QuoteDecision(Optional.empty(), Optional.empty(), QuoteDecision.Reason.NOT_READY);
        maintain(OwnOrder.Side.BUY, desired.bid()); maintain(OwnOrder.Side.SELL, desired.ask());
        gateway.drain();
    }
    private void maintain(OwnOrder.Side side, Optional<QuoteDecision.Quote> target) {
        String root = roots.get(side);
        if (root != null) {
            var actual = risk.order(root);
            if (actual.terminal() && actual.pending().isEmpty() && !actual.reconciliationRequired()) { roots.remove(side); root = null; }
            else {
                if (actual.pending().isPresent() || actual.status() == OwnOrder.Status.PENDING_NEW || actual.reconciliationRequired()) return;
                boolean passive = side == OwnOrder.Side.BUY ? actual.price().longValueExact() < market.bestAskTicks() : actual.price().longValueExact() > market.bestBidTicks();
                boolean change = target.isEmpty() || !passive || actual.leavesQty() != target.orElseThrow().quantity()
                        || Math.absExact(Math.subtractExact(actual.price().longValueExact(), target.orElseThrow().priceTicks())) >= parameters.requoteThresholdTicks();
                if (change && gateway.status().availableTokens() > 0) {
                    var decision = gateway.submit(new GatewayCommand(account, new OrderCommand.Cancel(id(), root), deadline()));
                    if (admitted(decision)) cancels = Math.incrementExact(cancels);
                    countReject(decision);
                }
                return; // Even a SENT cancel has not confirmed cancellation.
            }
        }
        if (target.isEmpty() || !gateway.status().tradingReady() || gateway.status().availableTokens() == 0) return;
        var quote = target.orElseThrow();
        // Pending opposite cancels remain executable: never cross our old quote with a new side.
        for (var other : risk.orders()) if (other.side() != side && !other.terminal() && other.leavesQty() > 0
                && (side == OwnOrder.Side.BUY ? quote.priceTicks() >= other.price().longValueExact() : quote.priceTicks() <= other.price().longValueExact())) return;
        String request = id(); roots.put(side, request);
        try {
            var decision = gateway.submit(new GatewayCommand(account, new OrderCommand.New(request, symbol, side, quote.quantity(), BigDecimal.valueOf(quote.priceTicks())), deadline()));
            if (admitted(decision)) updates = Math.incrementExact(updates); else roots.remove(side);
            countReject(decision);
        } catch (RuntimeException uncertain) {
            if (!risk.snapshot().reservations().containsKey(request)) roots.remove(side);
            gateway.onTransportDisconnected(); throw uncertain;
        }
    }
    private static boolean admitted(GatewayDecision d) {
        return d.disposition() == GatewayDecision.Disposition.SENT || d.disposition() == GatewayDecision.Disposition.QUEUED || d.disposition() == GatewayDecision.Disposition.UNKNOWN;
    }
    private void countReject(GatewayDecision decision) {
        if (decision.reason() == GatewayDecision.Reason.RISK_REJECTED) rejects = Math.incrementExact(rejects);
    }
    private String id() {
        String id;
        do { id = "MM" + (nextId = Math.incrementExact(nextId)); } while (risk.snapshot().reservations().containsKey(id));
        return id;
    }
    private long deadline() { return Math.addExact(clock.getAsLong(), parameters.commandTtlNanos()); }
    public InventorySnapshot inventory() {
        var p = risk.snapshot().positions().get(new RiskSnapshot.PositionKey(account, symbol));
        return p == null ? new InventorySnapshot(0, 0, 0) : new InventorySnapshot(p.position(), p.outstandingBuyQty(), p.outstandingSellQty(),
                managedLeaves(OwnOrder.Side.BUY), managedLeaves(OwnOrder.Side.SELL));
    }
    private long managedLeaves(OwnOrder.Side side) { return roots.containsKey(side) ? risk.order(roots.get(side)).leavesQty() : 0; }

    /** Only authoritative application updates from the exchange adapter, never L3 touches. */
    public boolean onExecution(OrderUpdate event) {
        try {
            if (!symbol.equals(event.symbol())) throw new IllegalArgumentException("execution symbol");
            StrategyLedger candidate = ledger;
            boolean unique = false;
            if (event.kind() == OrderUpdate.Kind.FILL) {
                candidate = ledger.copy(); unique = candidate.fill(event);
                if (!unique) return false; // Also covers fills already included in authoritative recovery.
            }
            boolean applied = gateway.onEvent(event);
            if (event.kind() == OrderUpdate.Kind.FILL) {
                if (unique != applied || inventory().position() != candidate.position) throw new IllegalStateException("execution accounting mismatch");
                ledger = candidate;
            }
            return applied;
        } catch (RuntimeException failure) { gateway.activateKillSwitch(KillReason.PROTOCOL); throw failure; }
    }

    /** Missing trades need an ordered, priced execution journal together with status authority.
     * Both accounting candidates must agree before commit. Corrections are outside this lab.
     */
    public boolean onReconciliationCompleted(ReconciliationResult result) {
        return onReconciliationCompleted(result, java.util.List.of());
    }
    public boolean onReconciliationCompleted(ReconciliationResult result, java.util.List<OrderUpdate> recoveredExecutions) {
        try {
            if (inventory().position() != ledger.position) return false;
            var candidate = ledger.copy(); var deltas = new java.util.HashMap<String, Long>();
            var authorities = new java.util.HashMap<String, org.hft.experiments.fix.ExecutionJournal.Reconciliation>();
            for (var a : result.orders()) if (authorities.put(a.rootId(), a) != null) return false;
            for (var fill : java.util.List.copyOf(recoveredExecutions)) {
                var order = risk.order(fill.clOrdId()); var a = authorities.get(order.rootId());
                if (a == null || fill.kind() != OrderUpdate.Kind.FILL || !fill.symbol().equals(symbol) || fill.side() != order.side()
                        || !fill.exchangeOrderId().equals(a.exchangeOrderId()) || fill.price().signum() <= 0
                        || (fill.side() == OwnOrder.Side.BUY ? fill.price().compareTo(order.price()) > 0 : fill.price().compareTo(order.price()) < 0)) return false;
                if (candidate.fill(fill)) deltas.merge(order.rootId(), fill.quantity(), Math::addExact);
            }
            long position = 0;
            for (var order : risk.orders()) {
                var a = authorities.get(order.rootId()); long qty = a == null ? order.cumQty() : a.cumQty();
                if (qty != Math.addExact(order.cumQty(), deltas.getOrDefault(order.rootId(), 0L))) return false;
                position = order.side() == OwnOrder.Side.BUY ? Math.addExact(position, qty) : Math.subtractExact(position, qty);
            }
            if (position != candidate.position || !gateway.onReconciliationCompleted(result)) return false;
            ledger = candidate; return true;
        } catch (RuntimeException mismatch) { return false; }
    }
    public QuoteDecision desired() { return desired; }
    public Map<OwnOrder.Side, String> workingRoots() { return Map.copyOf(roots); }
    public StrategySnapshot snapshot() { return ledger.snapshot(updates, rejects, cancels); }
}
