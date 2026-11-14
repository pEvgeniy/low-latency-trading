package org.hft.strategy;

import org.hft.orders.OrderCommand;
import org.hft.orders.OrderUpdate;
import org.hft.orders.OwnOrder;
import org.hft.gateway.*;
import org.hft.risk.PreTradeRiskManager;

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
    private final BigDecimal pricePerTickUnit;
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
        this(account,symbol,risk,gateway,clock,parameters,BigDecimal.ONE);
    }

    /** Boundary conversion: one strategy tick times one integer quantity lot, in quote currency. */
    public QuoteManager(String account,String symbol,PreTradeRiskManager risk,GatewayControl gateway,
                        LongSupplier clock,StrategyParameters parameters,BigDecimal pricePerTickUnit) {
        this.pricePerTickUnit=Objects.requireNonNull(pricePerTickUnit);
        if(pricePerTickUnit.signum()<=0)throw new IllegalArgumentException("tick/lot value");
        pricePerTickUnit.multiply(BigDecimal.valueOf(PreTradeRiskManager.MONEY_SCALE)).longValueExact();
        this.account = Objects.requireNonNull(account); this.symbol = Objects.requireNonNull(symbol);
        this.risk = Objects.requireNonNull(risk); this.gateway = Objects.requireNonNull(gateway);
        this.clock = Objects.requireNonNull(clock); this.parameters = Objects.requireNonNull(parameters);
        if (account.isBlank() || symbol.isBlank() || risk.orders().stream().anyMatch(o -> o.symbol().equals(symbol))
                || risk.snapshot().positions().entrySet().stream().anyMatch(e -> e.getKey().account().equals(account) && e.getKey().symbol().equals(symbol) && e.getValue().position() != 0))
            throw new IllegalArgumentException("dedicated zero-initial-state strategy account required");
    }

    public void onMarket(MarketSnapshot observation) {
        onMarket(observation, null);
    }

    /** Optional synchronous timing boundary after pure strategy evaluation, before gateway admission. */
    public void onMarket(MarketSnapshot observation, Runnable afterEvaluation) { onMarket(observation,afterEvaluation,true); }

    /** Update market/accounting observations without automatically creating orders (fixture controls). */
    public void onMarket(MarketSnapshot observation,Runnable afterEvaluation,boolean dispatchQuotes) {
        try {
            if (!symbol.equals(observation.symbol())) throw new IllegalArgumentException("strategy symbol");
            if (market != null && observation.receivedNanos() < market.receivedNanos()) throw new IllegalArgumentException("out-of-order market snapshot");
            var current = new MarketSnapshot(symbol, observation.bestBidTicks(), observation.bestAskTicks(), observation.receivedNanos(), clock.getAsLong(), observation.tradingReady());
            var candidate = ledger.copy(); candidate.market(current.midHalfTicks());
            risk.marketData(symbol, new PreTradeRiskManager.MarketData(moneyUnits(current.bestBidTicks()),
                    moneyUnits(current.bestAskTicks()), current.receivedNanos(), current.tradingReady()));
            market = current; ledger = candidate;
            if(dispatchQuotes)refreshQuotes(afterEvaluation);
            else desired=strategy.evaluate(current,inventory(),parameters);
        } catch (RuntimeException failure) { gateway.activateKillSwitch(KillReason.PROTOCOL); throw failure; }
    }

    private void refreshQuotes(Runnable afterEvaluation) {
        var current = new MarketSnapshot(symbol, market.bestBidTicks(), market.bestAskTicks(), market.receivedNanos(), clock.getAsLong(), market.tradingReady());
        var inventory = inventory();
        desired = strategy.evaluate(current, inventory, parameters);
        if (afterEvaluation != null) afterEvaluation.run();
        if (!gateway.status().tradingReady()) desired = new QuoteDecision(Optional.empty(), Optional.empty(), QuoteDecision.Reason.NOT_READY);
        maintainQuote(OwnOrder.Side.BUY, desired.bid()); maintainQuote(OwnOrder.Side.SELL, desired.ask());
        gateway.drain();
    }
    private void maintainQuote(OwnOrder.Side side, Optional<QuoteDecision.Quote> target) {
        String root = roots.get(side);
        if (root != null) {
            var actual = risk.order(root);
            if (actual.terminal() && actual.pending().isEmpty() && !actual.reconciliationRequired()) { roots.remove(side); }
            else {
                cancelQuoteIfChanged(side, root, actual, target);
                return; // Even a SENT cancel has not confirmed cancellation.
            }
        }
        if (target.isEmpty() || !gateway.status().tradingReady() || gateway.status().availableTokens() == 0) return;
        var quote = target.orElseThrow();
        // Pending opposite cancels remain executable: never cross our old quote with a new side.
        for (var other : risk.orders()) if (other.symbol().equals(symbol) && other.side() != side && !other.terminal() && other.leavesQty() > 0
                && (side == OwnOrder.Side.BUY ? quote.priceTicks() >= priceTicks(other.price()) : quote.priceTicks() <= priceTicks(other.price()))) return;
        submitNewQuote(side, quote);
    }

    private void cancelQuoteIfChanged(OwnOrder.Side side, String root, OwnOrder actual, Optional<QuoteDecision.Quote> target) {
        if (actual.pending().isPresent() || actual.status() == OwnOrder.Status.PENDING_NEW || actual.reconciliationRequired()) return;
        boolean passive = side == OwnOrder.Side.BUY ? priceTicks(actual.price()) < market.bestAskTicks()
                : priceTicks(actual.price()) > market.bestBidTicks();
        boolean change = target.isEmpty() || !passive || actual.leavesQty() != target.orElseThrow().quantity()
                || Math.absExact(Math.subtractExact(priceTicks(actual.price()), target.orElseThrow().priceTicks())) >= parameters.requoteThresholdTicks();
        if (change && gateway.status().availableTokens() > 0) {
            var decision = gateway.submit(new GatewayCommand(account, new OrderCommand.Cancel(nextRequestId(), root), commandDeadlineNanos()));
            if (wasAdmitted(decision)) cancels = Math.incrementExact(cancels);
            recordRiskRejection(decision);
        }
    }

    private void submitNewQuote(OwnOrder.Side side, QuoteDecision.Quote quote) {
        String request = nextRequestId(); roots.put(side, request);
        try {
            var decision = gateway.submit(new GatewayCommand(account, new OrderCommand.New(request, symbol, side, quote.quantity(), pricePerTickUnit.multiply(BigDecimal.valueOf(quote.priceTicks()))), commandDeadlineNanos()));
            if (wasAdmitted(decision)) updates = Math.incrementExact(updates); else roots.remove(side);
            recordRiskRejection(decision);
        } catch (RuntimeException uncertain) {
            if (!risk.snapshot().reservations().containsKey(request)) roots.remove(side);
            gateway.onTransportDisconnected(); throw uncertain;
        }
    }
    private static boolean wasAdmitted(GatewayDecision d) {
        return d.disposition() == GatewayDecision.Disposition.SENT || d.disposition() == GatewayDecision.Disposition.QUEUED || d.disposition() == GatewayDecision.Disposition.UNKNOWN;
    }
    private void recordRiskRejection(GatewayDecision decision) {
        if (decision.reason() == GatewayDecision.Reason.RISK_REJECTED) rejects = Math.incrementExact(rejects);
    }
    private String nextRequestId() {
        String id;
        do { id = "MM" + (nextId = Math.incrementExact(nextId)); } while (risk.snapshot().reservations().containsKey(id));
        return id;
    }
    private long commandDeadlineNanos() { return Math.addExact(clock.getAsLong(), parameters.commandTtlNanos()); }
    private long moneyUnits(long ticks){return pricePerTickUnit.multiply(BigDecimal.valueOf(ticks)).multiply(BigDecimal.valueOf(PreTradeRiskManager.MONEY_SCALE)).longValueExact();}
    private long priceTicks(BigDecimal money){return money.divide(pricePerTickUnit).longValueExact();}
    private OrderUpdate ledgerEvent(OrderUpdate e){return new OrderUpdate(e.eventId(),e.kind(),e.clOrdId(),e.origClOrdId(),e.exchangeOrderId(),e.symbol(),e.side(),e.quantity(),BigDecimal.valueOf(priceTicks(e.price())),e.dead());}
    public InventorySnapshot inventory() {
        var p = risk.positionExposure(account, symbol);
        return p == null ? new InventorySnapshot(0, 0, 0, 0, 0) : new InventorySnapshot(p.position(), p.outstandingBuyQty(), p.outstandingSellQty(),
                managedLeaves(OwnOrder.Side.BUY), managedLeaves(OwnOrder.Side.SELL));
    }
    private long managedLeaves(OwnOrder.Side side) { return roots.containsKey(side) ? risk.order(roots.get(side)).leavesQty() : 0; }

    /** Only authoritative application updates from the exchange adapter, never L3 touches. */
    public boolean onExecution(OrderUpdate event) {
        try {
            if (!symbol.equals(event.symbol())) throw new IllegalArgumentException("execution symbol");
            StrategyLedger.PreparedFill prepared = null;
            if (event.kind() == OrderUpdate.Kind.FILL) {
                prepared = ledger.prepareFill(ledgerEvent(event));
                if (prepared == null) return false; // Also covers fills already included in authoritative recovery.
            }
            boolean applied = gateway.onEvent(event);
            if (event.kind() == OrderUpdate.Kind.FILL) {
                if (!applied || inventory().position() != prepared.position()) throw new IllegalStateException("execution accounting mismatch");
                ledger.commitFill(prepared);
            }
            return applied;
        } catch (RuntimeException failure) { gateway.activateKillSwitch(KillReason.PROTOCOL); throw failure; }
    }

    /** Reconcile accounting and order state together; missing fills require priced execution authority. */
    public boolean onReconciliationCompleted(ReconciliationResult result, java.util.List<OrderUpdate> recoveredExecutions) {
        try {
            if (inventory().position() != ledger.position()) return false;
            var candidate = ledger.copy(); var deltas = new java.util.HashMap<String, Long>();
            var authorities = new java.util.HashMap<String, org.hft.orders.ExecutionJournal.Reconciliation>();
            for (var a : result.orders()) if (authorities.put(a.rootId(), a) != null) return false;
            for (var fill : java.util.List.copyOf(recoveredExecutions)) {
                var order = risk.order(fill.clOrdId()); var a = authorities.get(order.rootId());
                if (a == null || fill.kind() != OrderUpdate.Kind.FILL || !fill.symbol().equals(symbol) || fill.side() != order.side()
                        || !fill.exchangeOrderId().equals(a.exchangeOrderId()) || fill.price().signum() <= 0
                        || (fill.side() == OwnOrder.Side.BUY ? fill.price().compareTo(order.price()) > 0 : fill.price().compareTo(order.price()) < 0)) return false;
                if (candidate.fill(ledgerEvent(fill))) deltas.merge(order.rootId(), fill.quantity(), Math::addExact);
            }
            long position = 0;
            for (var order : risk.orders()) {
                if(!order.symbol().equals(symbol))continue;
                var a = authorities.get(order.rootId()); long qty = a == null ? order.cumQty() : a.cumQty();
                if (qty != Math.addExact(order.cumQty(), deltas.getOrDefault(order.rootId(), 0L))) return false;
                position = order.side() == OwnOrder.Side.BUY ? Math.addExact(position, qty) : Math.subtractExact(position, qty);
            }
            if (position != candidate.position() || !gateway.onReconciliationCompleted(result)) return false;
            ledger = candidate; return true;
        } catch (RuntimeException mismatch) { return false; }
    }
    public QuoteDecision desired() { return desired; }
    public Map<OwnOrder.Side, String> workingRoots() { return Map.copyOf(roots); }
    public StrategySnapshot snapshot() { return ledger.snapshot(updates, rejects, cancels); }
}
