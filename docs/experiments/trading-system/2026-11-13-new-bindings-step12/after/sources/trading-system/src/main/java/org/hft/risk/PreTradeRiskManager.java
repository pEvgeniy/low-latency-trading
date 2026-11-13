package org.hft.risk;

import org.hft.orders.ExecutionJournal;
import org.hft.orders.OrderReport;
import org.hft.orders.OrderCommand;
import org.hft.orders.OrderLifecycleTracker;
import org.hft.orders.OrderUpdate;
import org.hft.orders.OwnOrder;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

import static org.hft.risk.RiskDecision.Reason.APPROVED;
import static org.hft.risk.RiskDecision.Reason.ARITHMETIC_OVERFLOW;
import static org.hft.risk.RiskDecision.Reason.DUPLICATE_REQUEST;
import static org.hft.risk.RiskDecision.Reason.INVALID_ORDER_STATE;
import static org.hft.risk.RiskDecision.Reason.KILL_SWITCH;
import static org.hft.risk.RiskDecision.Reason.MAX_ORDER_NOTIONAL;
import static org.hft.risk.RiskDecision.Reason.MAX_ORDER_QTY;
import static org.hft.risk.RiskDecision.Reason.MAX_OUTSTANDING_NOTIONAL;
import static org.hft.risk.RiskDecision.Reason.MAX_POSITION;
import static org.hft.risk.RiskDecision.Reason.NOT_TRADING_READY;
import static org.hft.risk.RiskDecision.Reason.PRICE_OUTSIDE_COLLAR;
import static org.hft.risk.RiskDecision.Reason.RECONCILIATION_REQUIRED;
import static org.hft.risk.RiskDecision.Reason.STALE_MARKET_DATA;
import static org.hft.risk.RiskDecision.Reason.UNKNOWN_ACCOUNT;
import static org.hft.risk.RiskDecision.Reason.UNKNOWN_INSTRUMENT;
import static org.hft.risk.RiskSnapshot.Exposure;
import static org.hft.risk.RiskSnapshot.OrderExposure;
import static org.hft.risk.RiskSnapshot.PositionKey;
import static org.hft.risk.RiskSnapshot.Scope;

/**
 * Correctness baseline. This monitor owns tracker, all accounting, gates and dispatch.
 * Check + candidate reservation + publication are one linearizable transition.
 * Gateway is synchronous, bounded lab work under the same monitor; no mutating callbacks.
 * All monetary arithmetic is checked fixed-point long. BigDecimal exists only at the legacy model boundary.
 */
public final class PreTradeRiskManager {
    public static final long MONEY_SCALE = 10_000;

    public record MarketData(long bidUnits, long askUnits, long receivedNanos, boolean tradingReady) {
        public MarketData {
            if (bidUnits <= 0 || askUnits < bidUnits || receivedNanos < 0)
                throw new IllegalArgumentException("market data");
        }
    }

    private record Accounting(Map<PositionKey, Exposure> positions, Scope global, Map<String, Scope> accounts,
                              Map<String, Scope> instruments, Map<String, OrderExposure> orders, long maxCumQty) {
    }

    /** Null key denotes a full independent recomputation; otherwise all values are prepared before publication. */
    private record AccountingChange(Accounting accounting, PositionKey key, String root, Exposure exposure,
                                    OrderExposure orderExposure, Scope account, Scope instrument) { }

    private static final class Slot {
        final RiskReservation token;
        RiskReservation.State state = RiskReservation.State.RESERVED;

        Slot(RiskReservation token) {
            this.token = token;
        }
    }

    private final RiskLimits limits;
    private final OrderGateway gateway;
    private final LongSupplier clock;
    private Map<String, String> accountsByRoot = new LinkedHashMap<>();
    private final Map<String, Slot> reservations = new LinkedHashMap<>();
    private final Map<String, MarketData> marketData = new HashMap<>();
    private OrderLifecycleTracker tracker = new OrderLifecycleTracker();
    private Accounting accounting;
    private boolean tradingReady;
    private boolean killSwitch;
    private boolean mismatch;
    private RiskReservation dispatching;
    private Predicate<RiskReservation> dispatchGuard = ignored -> true;
    private boolean dispatchGuardInstalled;

    public PreTradeRiskManager(RiskLimits limits, OrderGateway gateway, LongSupplier clock) {
        this.limits = Objects.requireNonNull(limits);
        this.gateway = Objects.requireNonNull(gateway);
        this.clock = Objects.requireNonNull(clock);
        accounting = calculate(tracker, accountsByRoot);
    }

    public synchronized void tradingReady(boolean ready) {
        notDispatching();
        tradingReady = ready;
    }

    public synchronized void killSwitch(boolean enabled) {
        notDispatching();
        killSwitch = enabled;
    }

    /** O(1) observation under the accounting monitor; does not copy portfolio or request history. */
    public synchronized boolean killSwitch() {
        return killSwitch;
    }

    public synchronized void marketData(String symbol, MarketData quote) {
        notDispatching();
        if (!limits.instruments().containsKey(symbol)) throw new IllegalArgumentException("unsupported instrument");
        Math.addExact(quote.askUnits(), limits.priceCollarUnits());
        marketData.put(symbol, quote);
    }

    public synchronized RiskDecision reserveNew(String account, OrderCommand.New command) {
        return reserve(account, command);
    }

    public synchronized RiskDecision reserveReplace(OrderCommand.Replace command) {
        String account = accountsByRoot.get(command.rootId());
        return account == null ? reject(INVALID_ORDER_STATE, command.rootId()) : reserve(account, command);
    }

    /**
     * Cancel retains the existing exposure and is available under market-data/kill-switch restrictions.
     */
    public synchronized RiskDecision reserveCancel(OrderCommand.Cancel command) {
        String account = accountsByRoot.get(command.rootId());
        return account == null ? reject(INVALID_ORDER_STATE, command.rootId()) : reserve(account, command);
    }

    private RiskDecision reserve(String account, OrderCommand command) {
        notDispatching();
        if (!limits.accounts().containsKey(account)) return reject(UNKNOWN_ACCOUNT, account);
        if (reservations.containsKey(command.requestId())) return reject(DUPLICATE_REQUEST, command.requestId());
        if (requiresReconciliation()) return reject(RECONCILIATION_REQUIRED, "account-state");
        try {
            return reserveWithinLimits(account, command);
        } catch (ArithmeticException overflow) {
            return reject(ARITHMETIC_OVERFLOW, "fixed-point");
        } catch (IllegalArgumentException | java.util.NoSuchElementException invalid) {
            return reject(INVALID_ORDER_STATE, command.requestId());
        }
    }

    private RiskDecision reserveWithinLimits(String account, OrderCommand command) {
        String symbol = command instanceof OrderCommand.New order ? order.symbol() : tracker.order(root(command)).symbol();
        if (!limits.instruments().containsKey(symbol)) return reject(UNKNOWN_INSTRUMENT, symbol);
        long price = commandPrice(command);
        long quantity = command instanceof OrderCommand.New order ? order.quantity()
                : command instanceof OrderCommand.Replace replace ? replace.quantity() : 0;
        if (increasing(command)) {
            var gate = marketGate(symbol, price);
            if (gate != APPROVED) return reject(gate, symbol);
        }
        if (!(command instanceof OrderCommand.Cancel)) {
            var rejection = checkOrderLimits(account, symbol, quantity, price);
            if (rejection != null) return rejection;
        }
        return reserveCandidateOrder(account, command);
    }

    /** Null means all per-order budgets passed, matching the portfolioLimits convention. */
    private RiskDecision checkOrderLimits(String account, String symbol, long quantity, long price) {
        long notional = Math.multiplyExact(quantity, price);
        for (var budget : List.of(Map.entry("global", limits.global()),
                Map.entry("account:" + account, limits.accounts().get(account)),
                Map.entry("instrument:" + symbol, limits.instruments().get(symbol)))) {
            if (quantity > budget.getValue().maxOrderQty()) return reject(MAX_ORDER_QTY, budget.getKey());
            if (notional > budget.getValue().maxOrderNotional()) return reject(MAX_ORDER_NOTIONAL, budget.getKey());
        }
        return null;
    }

    private RiskDecision reserveCandidateOrder(String account, OrderCommand command) {
        if (command instanceof OrderCommand.New request) return reservePreparedNew(account, request);
        var candidate = tracker.copy();
        candidate.on(command); // Validate identity, actionability and pending action BEFORE publication.
        var bindings = new LinkedHashMap<>(accountsByRoot);
        bindings.put(root(command), account);
        var proposed = calculate(candidate, bindings);
        if (!(command instanceof OrderCommand.Cancel)) {
            var decision = portfolioLimits(proposed);
            if (decision != null) return decision;
        }
        var token = new RiskReservation(this, account, command);
        commit(candidate, bindings, proposed);
        reservations.put(command.requestId(), new Slot(token));
        return RiskDecision.approved(token);
    }

    private RiskDecision reservePreparedNew(String account, OrderCommand.New command) {
        var prepared = tracker.prepareNew(command);
        var proposed = prepareNewAccounting(account, prepared.order());
        var decision = portfolioLimits(proposed.accounting(), proposed);
        if (decision != null) return decision;
        var token = new RiskReservation(this, account, command);
        var slot = new Slot(token);
        tracker.commitNew(prepared);
        // The monitor stays held through publication; no fallible validation or callbacks remain.
        // Owner-held bindings never escape. VM allocation failures are excluded from the contract.
        accountsByRoot.put(command.requestId(), account);
        commitAccountingChange(proposed, accountsByRoot);
        reservations.put(command.requestId(), slot);
        return RiskDecision.approved(token);
    }

    public synchronized OrderGateway.Outcome submit(RiskReservation token) {
        notDispatching();
        var slot = requireToken(token);
        if (slot.state != RiskReservation.State.RESERVED)
            throw new IllegalStateException("reservation already handled");
        var order = tracker.order(root(token.command()));
        if (order.pending().isEmpty() || !order.pending().get().requestId().equals(token.requestId())) {
            slot.state = RiskReservation.State.NOT_SENT;
            return OrderGateway.Outcome.DEFINITELY_NOT_SENT;
        }
        if (order.terminal()) {
            notSent(slot);
            return OrderGateway.Outcome.DEFINITELY_NOT_SENT;
        }
        // Time/readiness/kill can change BETWEEN reserve and submit. No transport call after a failed recheck.
        if (requiresReconciliation() || (increasing(token.command())
                && marketGate(order.symbol(), commandPrice(token.command())) != APPROVED)) {
            notSent(slot);
            return OrderGateway.Outcome.DEFINITELY_NOT_SENT;
        }
        if (!dispatchGuard.test(token)) {
            notSent(slot);
            return OrderGateway.Outcome.DEFINITELY_NOT_SENT;
        }
        slot.state = RiskReservation.State.SENDING;
        dispatching = token;
        OrderGateway.Outcome outcome;
        try {
            outcome = Objects.requireNonNull(gateway.submit(token));
        } catch (OrderGateway.NotSentException knownLocalFailure) {
            outcome = OrderGateway.Outcome.DEFINITELY_NOT_SENT;
        } catch (RuntimeException uncertainFailure) {
            outcome = OrderGateway.Outcome.UNKNOWN;
        } finally {
            dispatching = null;
        }
        switch (outcome) {
            case SENT -> slot.state = RiskReservation.State.SENT;
            case DEFINITELY_NOT_SENT -> notSent(slot);
            case UNKNOWN -> {
                slot.state = RiskReservation.State.UNKNOWN;
                block("transport send outcome unknown"); // Retain both old and proposed obligations.
            }
        }
        return outcome;
    }

    /**
     * Called only by the synchronous gateway on the dispatching thread before any send.
     */
    void verifyDispatch(RiskReservation token) {
        if (!Thread.holdsLock(this) || dispatching != token || requireToken(token).state != RiskReservation.State.SENDING) {
            throw new IllegalStateException("gateway call without an active risk reservation");
        }
    }

    private Slot requireToken(RiskReservation token) {
        Objects.requireNonNull(token);
        var slot = reservations.get(token.requestId());
        if (slot == null || slot.token != token) throw new IllegalArgumentException("foreign/unreserved capability");
        return slot;
    }

    private void notSent(Slot slot) {
        var candidate = tracker.copy();
        candidate.on(new ExecutionJournal.LocalNotSent(slot.token.requestId()));
        var proposed = calculate(candidate, accountsByRoot);
        commit(candidate, accountsByRoot, proposed);
        slot.state = RiskReservation.State.NOT_SENT;
    }

    /** Local queue expiry/admission failure: only a NEVER-DISPATCHED reservation can be released. */
    public synchronized void releaseIfSafe(RiskReservation token) {
        notDispatching();
        var slot = requireToken(token);
        if (slot.state != RiskReservation.State.RESERVED) throw new IllegalStateException("send outcome is not locally unsent");
        var order = tracker.order(root(token.command()));
        if (order.pending().filter(p -> p.requestId().equals(token.requestId())).isPresent()) notSent(slot);
        else slot.state = RiskReservation.State.NOT_SENT;
    }

    /** Read-only bridges for admission control; all are governed by this same monitor. */
    public synchronized boolean tradingReady() { return tradingReady; }
    /** Same reconciliation predicate as snapshot(); scans the owner-held tracker without a detached view. */
    public synchronized boolean reconciliationRequired() { return requiresReconciliation(); }
    public synchronized boolean increasesRisk(OrderCommand command) { return increasing(command); }
    public synchronized boolean connected() { return tracker.view().connected(); }
    public synchronized List<OwnOrder> orders() { return tracker.view().orders(); }

    /** Optional one-time owner binding; checked under this monitor at the final dispatch boundary. */
    public synchronized void installDispatchGuard(Predicate<RiskReservation> guard) {
        notDispatching();
        if (dispatchGuardInstalled) throw new IllegalStateException("dispatch control already installed");
        dispatchGuard = Objects.requireNonNull(guard);
        dispatchGuardInstalled = true;
    }

    /**
     * Reports enter once here. The tracker deduplicates executions; accounting derives from its cumulative state.
     */
    public synchronized boolean onEvent(ExecutionJournal.Entry event) {
        notDispatching();
        if (!(event instanceof OrderReport || event instanceof OrderUpdate || event instanceof ExecutionJournal.Connection
                || event instanceof ExecutionJournal.Halt))
            throw new IllegalArgumentException("use reservation/reconciliation APIs");
        try {
            String client = event instanceof OrderReport m ? m.clOrdId() : event instanceof OrderUpdate u ? u.clOrdId() : null;
            if (client != null && reservations.containsKey(client)
                    && reservations.get(client).state == RiskReservation.State.RESERVED) {
                throw new IllegalArgumentException("report for a command never dispatched");
            }
            if (event instanceof OrderReport || event instanceof OrderUpdate) {
                var report = tracker.prepareReport(event);
                if (report.isEmpty()) return false;
                var prepared = report.orElseThrow();
                var proposed = prepareReportAccounting(prepared);
                tracker.commitReport(prepared);
                commitAccountingChange(proposed, accountsByRoot);
                return true;
            }
            var candidate = tracker.copy();
            if (!candidate.on(event)) return false;
            var proposed = calculate(candidate, accountsByRoot);
            commit(candidate, accountsByRoot, proposed);
            return true;
        } catch (RuntimeException inconsistent) {
            block("inconsistent order event: " + inconsistent.getMessage());
            throw inconsistent;
        }
    }

    /**
     * Full trusted ordered boundary, atomic across ALL supplied orders. No release on an untrusted notification.
     */
    public synchronized void reconcile(List<ExecutionJournal.Reconciliation> authority) {
        notDispatching();
        var candidate = tracker.copy();
        if (!candidate.view().halted()) candidate.on(new ExecutionJournal.Halt("explicit risk reconciliation"));
        for (var snapshot : List.copyOf(authority)) candidate.on(snapshot);
        candidate.on(new ExecutionJournal.Resume()); // All orders must be resolved and connection restored.
        var proposed = calculate(candidate, accountsByRoot);
        commit(candidate, accountsByRoot, proposed);
        mismatch = false;
        reservations.values().forEach(slot -> {
            if (slot.state == RiskReservation.State.UNKNOWN || slot.state == RiskReservation.State.RESERVED) {
                slot.state = RiskReservation.State.RECONCILED;
            }
        });
    }

    public synchronized OwnOrder order(String root) {
        return tracker.order(root);
    }

    public synchronized List<ExecutionJournal.Entry> journal() {
        return tracker.journal();
    }

    /** Expected O(1) read of one immutable accounting cell; null when the cell is absent. No state changes. */
    public synchronized Exposure positionExposure(String account, String symbol) {
        return accounting.positions().get(new PositionKey(account, symbol));
    }

    public synchronized RiskSnapshot snapshot() {
        var states = new LinkedHashMap<String, RiskReservation.State>();
        reservations.forEach((id, slot) -> states.put(id, slot.state));
        return new RiskSnapshot(tradingReady, killSwitch, requiresReconciliation(), accounting.positions(), accounting.global(),
                accounting.accounts(), accounting.instruments(), accounting.orders(), states);
    }

    private void block(String reason) {
        var candidate = tracker.copy();
        if (!candidate.view().halted()) candidate.on(new ExecutionJournal.Halt(reason));
        commit(candidate, accountsByRoot, accounting); // Last valid risk quantities remain reserved.
        mismatch = true;
    }

    private boolean requiresReconciliation() {
        return mismatch || tracker.reconciliationRequired();
    }

    private void commit(OrderLifecycleTracker candidate, Map<String, String> bindings, Accounting proposed) {
        long started = org.hft.telemetry.TransactionProbe.ENABLED ? System.nanoTime() : 0;
        // Owner-internal bindings are either the existing map or an isolated reserve candidate.
        // All validation/allocation precedes these non-throwing publications under this monitor.
        tracker = candidate;
        accountsByRoot = bindings;
        accounting = proposed;
        if (org.hft.telemetry.TransactionProbe.ENABLED) org.hft.telemetry.TransactionProbe.record(
                org.hft.telemetry.TransactionProbe.Operation.RISK_COMMIT, started, 0);
    }

    private void notDispatching() {
        if (dispatching != null) throw new IllegalStateException("mutating gateway callback is forbidden");
    }

    private RiskDecision.Reason marketGate(String symbol, long price) {
        if (killSwitch) return KILL_SWITCH;
        var quote = marketData.get(symbol);
        if (!tradingReady || quote == null || !quote.tradingReady()) return NOT_TRADING_READY;
        long now = clock.getAsLong();
        if (now < quote.receivedNanos() || now - quote.receivedNanos() > limits.maxMarketAgeNanos())
            return STALE_MARKET_DATA;
        long low = Math.max(1, quote.bidUnits() - Math.min(quote.bidUnits() - 1, limits.priceCollarUnits()));
        long high = Math.addExact(quote.askUnits(), limits.priceCollarUnits());
        return price < low || price > high ? PRICE_OUTSIDE_COLLAR : APPROVED;
    }

    private boolean increasing(OrderCommand command) {
        if (command instanceof OrderCommand.New) return true;
        if (command instanceof OrderCommand.Cancel) return false;
        var replacement = (OrderCommand.Replace) command;
        var old = tracker.order(replacement.rootId());
        long proposedLeaves = Math.max(0, replacement.quantity() - old.cumQty());
        return proposedLeaves > old.leavesQty() || Math.multiplyExact(proposedLeaves, units(replacement.price()))
                > Math.multiplyExact(old.leavesQty(), units(old.price()));
    }

    private long commandPrice(OrderCommand command) {
        return command instanceof OrderCommand.New n ? units(n.price()) : command instanceof OrderCommand.Replace r
                ? units(r.price()) : units(tracker.order(root(command)).price());
    }

    private static String root(OrderCommand command) {
        return command instanceof OrderCommand.New n ? n.requestId() : command instanceof OrderCommand.Replace r
                ? r.rootId() : ((OrderCommand.Cancel) command).rootId();
    }

    private static long units(BigDecimal decimal) {
        long units = decimal.movePointRight(4).longValueExact();
        if (units <= 0) throw new IllegalArgumentException("invalid fixed-point price");
        return units;
    }

    private static RiskDecision reject(RiskDecision.Reason reason, String scope) {
        return RiskDecision.rejected(reason, scope);
    }

    private RiskDecision portfolioLimits(Accounting proposed) {
        return portfolioLimits(proposed, null);
    }

    private RiskDecision portfolioLimits(Accounting proposed, AccountingChange change) {
        var checks = new LinkedHashMap<String, Map.Entry<RiskLimits.Budget, Scope>>();
        checks.put("global", Map.entry(limits.global(), proposed.global()));
        proposed.accounts().forEach((account, exposure) -> checks.put("account:" + account,
                Map.entry(limits.accounts().get(account), change != null && change.key().account().equals(account) ? change.account() : exposure)));
        proposed.instruments().forEach((symbol, exposure) -> checks.put("instrument:" + symbol,
                Map.entry(limits.instruments().get(symbol), change != null && change.key().symbol().equals(symbol) ? change.instrument() : exposure)));
        for (var check : checks.entrySet()) {
            var budget = check.getValue().getKey();
            var exposure = check.getValue().getValue();
            if (exposure.grossWorstPosition() > budget.maxPosition()) return reject(MAX_POSITION, check.getKey());
            if (exposure.outstandingNotional() > budget.maxOutstandingNotional())
                return reject(MAX_OUTSTANDING_NOTIONAL, check.getKey());
        }
        return null;
    }

    private AccountingChange prepareNewAccounting(String account, OwnOrder order) {
        long started = org.hft.telemetry.TransactionProbe.ENABLED ? System.nanoTime() : 0;
        var key = new PositionKey(account, order.symbol());
        var oldCell = accounting.positions().get(key);
        if (oldCell == null) oldCell = new Exposure(0, 0, 0, 0, 0, 0);
        var nextOrder = orderExposure(order);
        long buys = order.side() == OwnOrder.Side.BUY
                ? Math.addExact(oldCell.outstandingBuyQty(), nextOrder.reservedQty()) : oldCell.outstandingBuyQty();
        long sells = order.side() == OwnOrder.Side.SELL
                ? Math.addExact(oldCell.outstandingSellQty(), nextOrder.reservedQty()) : oldCell.outstandingSellQty();
        long notional = Math.addExact(oldCell.outstandingNotional(), nextOrder.reservedNotional());
        // New is appended with CumQty=0: every existing signed position prefix is unchanged.
        var change = accountingChange(key, order.rootId(), oldCell, nextOrder, oldCell.position(), buys, sells,
                notional, accounting.maxCumQty());
        if (org.hft.telemetry.TransactionProbe.ENABLED) org.hft.telemetry.TransactionProbe.record(
                org.hft.telemetry.TransactionProbe.Operation.RISK_CALCULATE, started, 1);
        return change;
    }

    private AccountingChange prepareReportAccounting(OrderLifecycleTracker.PreparedReport report) {
        long started = org.hft.telemetry.TransactionProbe.ENABLED ? System.nanoTime() : 0;
        var before = report.before(); var after = report.after();
        long maxCum = Math.max(accounting.maxCumQty(), after.cumQty());
        int count = accounting.orders().size();
        // Full calculation checks signed position prefixes in insertion order. Near long boundaries
        // a final representable delta alone is insufficient: preserve those checks via the old path.
        if (count == 0 || maxCum > Long.MAX_VALUE / count) {
            return fullReportAccounting(report);
        }
        try {
            return incrementalReportAccounting(before, after, maxCum, started);
        } catch (ArithmeticException overflow) {
            // Preserve the original ordered calculation's rejection (and its diagnostics) on arithmetic errors.
            return fullReportAccounting(report);
        }
    }

    private AccountingChange fullReportAccounting(OrderLifecycleTracker.PreparedReport report) {
        return new AccountingChange(calculate(tracker, accountsByRoot, report), null, null, null, null, null, null);
    }

    private AccountingChange incrementalReportAccounting(OwnOrder before, OwnOrder after, long maxCum, long started) {
        String account = accountsByRoot.get(before.rootId());
        if (account == null) throw new IllegalArgumentException("unbound own order");
        var key = new PositionKey(account, before.symbol());
        var oldCell = Objects.requireNonNull(accounting.positions().get(key));
        var oldOrder = Objects.requireNonNull(accounting.orders().get(before.rootId()));
        var nextOrder = orderExposure(after);
        long positionDelta = Math.subtractExact(signedCum(after), signedCum(before));
        long position = Math.addExact(oldCell.position(), positionDelta);
        long buys = before.side() == OwnOrder.Side.BUY
                ? replaceAmount(oldCell.outstandingBuyQty(), oldOrder.reservedQty(), nextOrder.reservedQty()) : oldCell.outstandingBuyQty();
        long sells = before.side() == OwnOrder.Side.SELL
                ? replaceAmount(oldCell.outstandingSellQty(), oldOrder.reservedQty(), nextOrder.reservedQty()) : oldCell.outstandingSellQty();
        long notional = replaceAmount(oldCell.outstandingNotional(), oldOrder.reservedNotional(), nextOrder.reservedNotional());
        var change = accountingChange(key, before.rootId(), oldCell, nextOrder, position, buys, sells, notional, maxCum);
        if (org.hft.telemetry.TransactionProbe.ENABLED) org.hft.telemetry.TransactionProbe.record(
                org.hft.telemetry.TransactionProbe.Operation.RISK_CALCULATE, started, 2);
        return change;
    }

    private AccountingChange accountingChange(PositionKey key, String root, Exposure oldCell, OrderExposure nextOrder,
                                               long position, long buys, long sells, long notional, long maxCum) {
        long worstLong = Math.addExact(position, buys), worstShort = Math.subtractExact(position, sells);
        var cell = new Exposure(position, buys, sells, notional, worstLong, worstShort);
        long oldWorst = Math.max(Math.absExact(oldCell.worstLong()), Math.absExact(oldCell.worstShort()));
        long nextWorst = Math.max(Math.absExact(worstLong), Math.absExact(worstShort));
        var global = replaceScope(accounting.global(), oldWorst, nextWorst, oldCell.outstandingNotional(), notional);
        var accountScope = replaceScope(accounting.accounts().get(key.account()), oldWorst, nextWorst, oldCell.outstandingNotional(), notional);
        var instrument = replaceScope(accounting.instruments().get(key.symbol()), oldWorst, nextWorst, oldCell.outstandingNotional(), notional);
        var next = new Accounting(accounting.positions(), global, accounting.accounts(), accounting.instruments(), accounting.orders(), maxCum);
        return new AccountingChange(next, key, root, cell, nextOrder, accountScope, instrument);
    }

    private void commitAccountingChange(AccountingChange prepared, Map<String, String> bindings) {
        if (prepared.key() != null) {
            // New may insert a position/order key; reports replace existing keys. Arithmetic is complete.
            // These owner-held maps never escape; snapshot() copies their contents for external readers.
            prepared.accounting().positions().put(prepared.key(), prepared.exposure());
            prepared.accounting().orders().put(prepared.root(), prepared.orderExposure());
            prepared.accounting().accounts().put(prepared.key().account(), prepared.account());
            prepared.accounting().instruments().put(prepared.key().symbol(), prepared.instrument());
        }
        commit(tracker, bindings, prepared.accounting());
    }

    private static long signedCum(OwnOrder order) {
        return order.side() == OwnOrder.Side.BUY ? order.cumQty() : Math.negateExact(order.cumQty());
    }

    private static long replaceAmount(long total, long before, long after) {
        return Math.addExact(Math.subtractExact(total, before), after);
    }

    private static Scope replaceScope(Scope total, long beforeWorst, long afterWorst, long beforeNotional, long afterNotional) {
        return new Scope(replaceAmount(total.grossWorstPosition(), beforeWorst, afterWorst),
                replaceAmount(total.outstandingNotional(), beforeNotional, afterNotional));
    }

    private Accounting calculate(OrderLifecycleTracker source, Map<String, String> bindings) {
        return calculate(source, bindings, null);
    }

    private Accounting calculate(OrderLifecycleTracker source, Map<String, String> bindings,
                                 OrderLifecycleTracker.PreparedReport report) {
        long started = org.hft.telemetry.TransactionProbe.ENABLED ? System.nanoTime() : 0;
        return calculateOrders(report == null ? source.view().orders() : report.orders(), bindings, started);
    }

    private Accounting calculateOrders(List<OwnOrder> orders, Map<String, String> bindings, long started) {
        // Cell: actual position, outstanding BUY, outstanding SELL, gross open notional.
        var cells = new LinkedHashMap<PositionKey, long[]>();
        var orderExposures = new LinkedHashMap<String, OrderExposure>();
        long maxCum = 0;
        for (var order : orders) {
            accumulateOrderExposure(order, bindings, cells, orderExposures);
            maxCum = Math.max(maxCum, order.cumQty());
        }
        var result = aggregateAccountAndInstrumentExposure(cells, orderExposures, maxCum);
        if (org.hft.telemetry.TransactionProbe.ENABLED) org.hft.telemetry.TransactionProbe.record(
                org.hft.telemetry.TransactionProbe.Operation.RISK_CALCULATE, started, orders.size());
        return result;
    }

    private void accumulateOrderExposure(OwnOrder order, Map<String, String> bindings, Map<PositionKey, long[]> cells,
                                         Map<String, OrderExposure> orderExposures) {
        String account = bindings.get(order.rootId());
        if (account == null) throw new IllegalArgumentException("unbound own order");
        var cell = cells.computeIfAbsent(new PositionKey(account, order.symbol()), ignored -> new long[4]);
        cell[0] = Math.addExact(cell[0], order.side() == OwnOrder.Side.BUY ? order.cumQty() : Math.negateExact(order.cumQty()));
        var exposure = orderExposure(order);
        int sideIndex = order.side() == OwnOrder.Side.BUY ? 1 : 2;
        cell[sideIndex] = Math.addExact(cell[sideIndex], exposure.reservedQty());
        cell[3] = Math.addExact(cell[3], exposure.reservedNotional());
        orderExposures.put(order.rootId(), exposure);
    }

    private OrderExposure orderExposure(OwnOrder order) {
        long quantity = order.leavesQty();
        long notional = Math.multiplyExact(quantity, units(order.price()));
        if (order.pending().filter(p -> p.action() == OwnOrder.Action.REPLACE).isPresent()) {
            var pending = order.pending().orElseThrow();
            long proposedLeaves = Math.max(0, pending.quantity() - order.cumQty());
            quantity = Math.max(quantity, proposedLeaves);
            notional = Math.max(notional, Math.multiplyExact(proposedLeaves, units(pending.price())));
        }
        return new OrderExposure(quantity, notional);
    }

    private Accounting aggregateAccountAndInstrumentExposure(Map<PositionKey, long[]> cells,
                                                             Map<String, OrderExposure> orderExposures, long maxCum) {
        var positions = new LinkedHashMap<PositionKey, Exposure>();
        var accounts = new LinkedHashMap<String, Scope>();
        var instruments = new LinkedHashMap<String, Scope>();
        limits.accounts().keySet().forEach(id -> accounts.put(id, new Scope(0, 0)));
        limits.instruments().keySet().forEach(id -> instruments.put(id, new Scope(0, 0)));
        Scope global = new Scope(0, 0);
        for (var entry : cells.entrySet()) {
            var cell = entry.getValue();
            long worstLong = Math.addExact(cell[0], cell[1]), worstShort = Math.subtractExact(cell[0], cell[2]);
            var exposure = new Exposure(cell[0], cell[1], cell[2], cell[3], worstLong, worstShort);
            positions.put(entry.getKey(), exposure);
            long worst = Math.max(Math.absExact(worstLong), Math.absExact(worstShort));
            var scope = new Scope(worst, cell[3]);
            global = sum(global, scope);
            accounts.put(entry.getKey().account(), sum(accounts.get(entry.getKey().account()), scope));
            instruments.put(entry.getKey().symbol(), sum(instruments.get(entry.getKey().symbol()), scope));
        }
        // Owner-held mutable containers; external snapshots detach all maps and retain immutable values.
        return new Accounting(positions, global, accounts, instruments, orderExposures, maxCum);
    }

    private static Scope sum(Scope a, Scope b) {
        return new Scope(Math.addExact(a.grossWorstPosition(), b.grossWorstPosition()), Math.addExact(a.outstandingNotional(), b.outstandingNotional()));
    }
}
