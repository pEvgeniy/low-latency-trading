package org.hft.experiments.gateway;

import org.hft.experiments.fix.ExecutionJournal;
import org.hft.experiments.fix.OrderCommand;
import org.hft.experiments.fix.OwnOrder;
import org.hft.experiments.risk.OrderGateway;
import org.hft.experiments.risk.PreTradeRiskManager;
import org.hft.experiments.risk.RiskDecision;
import org.hft.experiments.risk.RiskReservation;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;

import static org.hft.experiments.gateway.GatewayDecision.Disposition.*;
import static org.hft.experiments.gateway.GatewayDecision.Reason.*;
import static org.hft.experiments.gateway.GatewayStatus.CancelState;
import static org.hft.experiments.gateway.GatewayStatus.State;

/**
 * Separate admission/lifecycle component. Every state transition, kill and actual guarded dispatch
 * takes the EXISTING risk monitor. No check/unlock/send race, no second lock order, no worker thread.
 * This is the synchronous mock baseline; transport callbacks must not mutate either component.
 */
public final class GatewayControl {
    public record ResetAuthorization(String operator, boolean authorized) {
        public ResetAuthorization { if (operator == null || operator.isBlank()) throw new IllegalArgumentException("operator"); }
    }
    private record Queued(GatewayCommand command, RiskReservation reservation) { }
    private static final class Attempt {
        String requestId;
        CancelState state = CancelState.WAITING;
    }
    private final PreTradeRiskManager risk;
    private final LongSupplier clock;
    private final TokenBucket bucket;
    private final int queueCapacity;
    private final Deque<Queued> ordinary = new ArrayDeque<>();
    private final Deque<Queued> urgent = new ArrayDeque<>();
    private final Map<String, GatewayDecision> decisions = new LinkedHashMap<>();
    private final Map<String, Attempt> cancels = new LinkedHashMap<>();
    private State state;
    private KillReason killReason;
    private boolean connected;
    private boolean reconciled;
    private long epoch;
    private long nextCancelId;
    private RiskReservation dispatchPermit;
    private GatewayCommand dispatchCommand;
    private ReconciliationResult completedResult;

    public GatewayControl(PreTradeRiskManager risk, LongSupplier monotonicNanos, int queueCapacity) {
        this(risk, monotonicNanos, queueCapacity, 5, 10);
    }
    public GatewayControl(PreTradeRiskManager risk, LongSupplier monotonicNanos, int queueCapacity, long capacity, long tokensPerSecond) {
        this.risk = Objects.requireNonNull(risk); this.clock = Objects.requireNonNull(monotonicNanos);
        if (queueCapacity < 1) throw new IllegalArgumentException("queue capacity");
        this.queueCapacity = queueCapacity;
        bucket = new TokenBucket(capacity, tokensPerSecond, monotonicNanos);
        synchronized (risk) {
            risk.installDispatchGuard(token -> token == dispatchPermit && dispatchCommand != null
                    && clock.getAsLong() < dispatchCommand.deadlineNanos() && admission(dispatchCommand.command()) == NONE);
            connected = risk.connected();
            reconciled = !risk.snapshot().reconciliationRequired();
            state = connected && reconciled && !risk.snapshot().killSwitch() ? State.ACTIVE : State.RECONCILING;
            if (state != State.ACTIVE) risk.killSwitch(true);
        }
    }

    /** Advisory check only: does not reserve exposure, consume tokens or authorize a later unlocked send. */
    public GatewayDecision evaluate(GatewayCommand command) {
        synchronized (risk) { return evaluateLocked(command); }
    }
    public GatewayDecision submit(GatewayCommand command) {
        synchronized (risk) {
            pump();
            var admission = evaluateLocked(command);
            if (admission.disposition() == REJECTED) return admission;
            RiskDecision reserved = switch (command.command()) {
                case OrderCommand.New n -> risk.reserveNew(command.account(), n);
                case OrderCommand.Replace r -> risk.reserveReplace(r);
                case OrderCommand.Cancel c -> risk.reserveCancel(c);
            };
            if (!reserved.approved()) return new GatewayDecision(REJECTED, RISK_REJECTED, Optional.of(reserved));
            var item = new Queued(command, reserved.reservation().orElseThrow());
            decisions.put(command.command().requestId(), GatewayDecision.of(QUEUED, NONE));
            if (command.command() instanceof OrderCommand.Cancel c) {
                urgent.addLast(item);
                var attempt = new Attempt(); attempt.requestId = c.requestId(); attempt.state = CancelState.QUEUED;
                cancels.put(c.rootId(), attempt); // Explicit new Cancel is the only local retry path.
            } else ordinary.addLast(item);
            pump();
            return decisions.get(command.command().requestId());
        }
    }
    public void drain() { synchronized (risk) { pump(); } }
    public Optional<GatewayDecision> decision(String requestId) {
        synchronized (risk) { return Optional.ofNullable(decisions.get(requestId)); }
    }

    public void activateKillSwitch(KillReason reason) {
        synchronized (risk) {
            Objects.requireNonNull(reason);
            if (state == State.ACTIVE) {
                state = State.HALTED; killReason = reason; reconciled = false; epoch = Math.incrementExact(epoch);
                completedResult = null;
                // A NEW incident may cover a previous explicitly failed manual cancel. Repeated kills do not retry.
                cancels.forEach((root, attempt) -> {
                    var order = risk.order(root);
                    if (!order.terminal() && order.pending().isEmpty()) { attempt.state = CancelState.WAITING; attempt.requestId = null; }
                });
            } else if (killReason == null) killReason = reason;
            risk.killSwitch(true); // Kill linearization point; same monitor remains held through every dispatch.
            dropAll(ordinary, HALTED);
            for (var order : risk.orders()) {
                if (!order.terminal() || order.pending().isPresent()) cancels.putIfAbsent(order.rootId(), new Attempt());
            }
            refreshAttempts();
            if (state == State.HALTED && incompleteCancels()) state = State.CANCELLING;
            pump();
        }
    }

    public void onTransportDisconnected() { synchronized (risk) { disconnected(); } }
    private void disconnected() {
        risk.killSwitch(true);
        if (killReason == null) killReason = KillReason.TRANSPORT;
        if (connected) {
            connected = false; epoch = Math.incrementExact(epoch);
            dropAll(ordinary, RECONCILING); dropAll(urgent, RECONCILING);
            if (risk.connected()) risk.onEvent(new ExecutionJournal.Connection(false));
        }
        state = State.RECONCILING; reconciled = false;
        completedResult = null;
    }
    public void onTransportReconnected() {
        synchronized (risk) {
            if (!connected) {
                if (!risk.connected()) risk.onEvent(new ExecutionJournal.Connection(true));
                connected = true;
            }
            // Deliberately no ACTIVE/reset/readiness transition here.
        }
    }
    public long beginReconciliation() {
        synchronized (risk) {
            risk.killSwitch(true); state = State.RECONCILING; reconciled = false; epoch = Math.incrementExact(epoch);
            completedResult = null;
            dropAll(ordinary, RECONCILING); dropAll(urgent, RECONCILING);
            return epoch;
        }
    }
    public boolean onReconciliationCompleted(ReconciliationResult result) {
        synchronized (risk) {
            if (state != State.RECONCILING || !connected || result.epoch() != epoch) return false;
            if (!result.consistent()) { reconciled = false; return false; }
            if (completedResult != null) {
                if (completedResult.equals(result)) return reconciled;
                reconciled = false; return false;
            }
            try {
                risk.reconcile(result.orders());
                reconciled = true; completedResult = result; refreshAttempts();
                return true; // Remain RECONCILING and keep risk kill latched until explicit authorization.
            } catch (RuntimeException mismatch) {
                reconciled = false;
                return false;
            }
        }
    }
    public boolean reset(ResetAuthorization authorization) {
        synchronized (risk) {
            Objects.requireNonNull(authorization);
            if (!authorization.authorized() || state != State.RECONCILING || !connected || !reconciled
                    || risk.snapshot().reconciliationRequired() || !risk.snapshot().tradingReady()
                    || queued() != 0) return false;
            risk.killSwitch(false); state = State.ACTIVE; killReason = null; cancels.clear();
            return true;
        }
    }

    public boolean onEvent(ExecutionJournal.Entry event) {
        synchronized (risk) {
            try {
                boolean applied = risk.onEvent(event);
                if (risk.snapshot().reconciliationRequired()) suspend();
                else pump(); // Fills and acknowledgements continue accounting while CANCELLING.
                return applied;
            } catch (RuntimeException invalid) {
                suspend();
                throw invalid;
            }
        }
    }
    public void onOrderStateChanged(OwnOrder order) {
        synchronized (risk) {
            risk.onOrderStateChanged(order);
            if (risk.snapshot().reconciliationRequired()) suspend();
        }
    }
    public GatewayStatus status() {
        synchronized (risk) {
            var attempts = new LinkedHashMap<String, GatewayStatus.CancelAttempt>();
            cancels.forEach((root, a) -> attempts.put(root, new GatewayStatus.CancelAttempt(Optional.ofNullable(a.requestId), a.state)));
            var snapshot = risk.snapshot();
            boolean ready = state == State.ACTIVE && connected && reconciled && snapshot.tradingReady()
                    && !snapshot.killSwitch() && !snapshot.reconciliationRequired();
            return new GatewayStatus(state, ready, connected, reconciled, epoch, queued(), bucket.availableTokens(),
                    Optional.ofNullable(killReason), attempts);
        }
    }

    private GatewayDecision evaluateLocked(GatewayCommand command) {
        Objects.requireNonNull(command);
        if (decisions.containsKey(command.command().requestId())) return GatewayDecision.of(REJECTED, DUPLICATE_REQUEST);
        if (clock.getAsLong() >= command.deadlineNanos()) return GatewayDecision.of(REJECTED, EXPIRED);
        var gate = admission(command.command());
        if (gate != NONE) return GatewayDecision.of(REJECTED, gate);
        if (queued() >= queueCapacity) return GatewayDecision.of(REJECTED, QUEUE_FULL);
        return GatewayDecision.of(bucket.availableTokens() > 0 ? ALLOWED : QUEUED, NONE);
    }
    private GatewayDecision.Reason admission(OrderCommand command) {
        if (!connected || state == State.RECONCILING || risk.snapshot().reconciliationRequired()) return RECONCILING;
        try {
            if (risk.increasesRisk(command)) {
                if (state != State.ACTIVE || risk.snapshot().killSwitch()) return HALTED;
                if (!risk.snapshot().tradingReady()) return NOT_READY;
            }
        } catch (RuntimeException invalidOrder) { return RISK_REJECTED; }
        return NONE;
    }

    private void pump() {
        try { pumpChecked(); }
        catch (RuntimeException failure) { suspend(); throw failure; }
    }
    private void pumpChecked() {
        expire(ordinary); expire(urgent);
        if (state == State.RECONCILING || !connected) return;
        if (risk.snapshot().reconciliationRequired()) { suspend(); return; }
        refreshAttempts();
        while (bucket.availableTokens() > 0 && state != State.RECONCILING) {
            if (!urgent.isEmpty()) dispatch(urgent.removeFirst());
            else {
                Queued emergency = emergencyCancel();
                if (emergency != null) dispatch(emergency);
                else if (!ordinary.isEmpty()) dispatch(ordinary.removeFirst());
                else break;
            }
            refreshAttempts();
        }
        if (state == State.CANCELLING && !incompleteCancels()) state = State.HALTED;
    }
    private void dispatch(Queued item) {
        try { dispatchChecked(item); }
        catch (RuntimeException failure) {
            var reserved = risk.snapshot().reservations().get(item.reservation().requestId());
            if (reserved == RiskReservation.State.RESERVED) drop(item, INTERNAL_ERROR);
            else decisions.put(item.reservation().requestId(), GatewayDecision.of(UNKNOWN, INTERNAL_ERROR));
            throw failure;
        }
    }
    private void dispatchChecked(Queued item) {
        String id = item.command().command().requestId();
        GatewayDecision.Reason gate = clock.getAsLong() >= item.command().deadlineNanos() ? EXPIRED : admission(item.command().command());
        if (gate != NONE) { drop(item, gate); return; }
        if (!bucket.tryConsume()) throw new IllegalStateException("single-owner token budget changed");
        OrderGateway.Outcome outcome;
        dispatchPermit = item.reservation();
        dispatchCommand = item.command();
        try { outcome = risk.submit(item.reservation()); }
        finally { dispatchPermit = null; dispatchCommand = null; }
        var disposition = switch (outcome) { case SENT -> SENT; case DEFINITELY_NOT_SENT -> NOT_SENT; case UNKNOWN -> UNKNOWN; };
        decisions.put(id, GatewayDecision.of(disposition, outcome == OrderGateway.Outcome.SENT ? NONE
                : outcome == OrderGateway.Outcome.UNKNOWN ? UNKNOWN_SEND
                : clock.getAsLong() >= item.command().deadlineNanos() ? EXPIRED : LOCAL_NOT_SENT));
        if (item.command().command() instanceof OrderCommand.Cancel cancel) {
            var attempt = cancels.get(cancel.rootId());
            attempt.state = switch (outcome) { case SENT -> CancelState.SENT; case DEFINITELY_NOT_SENT -> CancelState.NOT_SENT; case UNKNOWN -> CancelState.UNKNOWN; };
        }
        if (outcome == OrderGateway.Outcome.UNKNOWN) disconnected();
    }
    private Queued emergencyCancel() {
        if (state == State.ACTIVE) return null;
        for (var entry : cancels.entrySet()) {
            var attempt = entry.getValue();
            if (attempt.state != CancelState.WAITING) continue;
            var order = risk.order(entry.getKey());
            if (order.terminal() || order.pending().isPresent()) continue;
            String id;
            do { id = "GC" + (nextCancelId = Math.incrementExact(nextCancelId)); }
            while (risk.snapshot().reservations().containsKey(id));
            var cancel = new OrderCommand.Cancel(id, order.rootId());
            var reserved = risk.reserveCancel(cancel);
            if (!reserved.approved()) { attempt.state = CancelState.FAILED; continue; }
            attempt.requestId = id; attempt.state = CancelState.QUEUED;
            decisions.put(id, GatewayDecision.of(QUEUED, NONE));
            return new Queued(new GatewayCommand("", cancel, Long.MAX_VALUE), reserved.reservation().orElseThrow());
        }
        return null;
    }
    private void refreshAttempts() {
        for (var entry : cancels.entrySet()) {
            var order = risk.order(entry.getKey()); var attempt = entry.getValue();
            if (order.terminal() && order.pending().isEmpty()) attempt.state = CancelState.COMPLETE;
            else if (order.pending().filter(p -> p.action() == OwnOrder.Action.CANCEL).isPresent()) {
                if (attempt.requestId == null) {
                    attempt.requestId = order.pending().orElseThrow().requestId(); attempt.state = CancelState.ALREADY_PENDING;
                }
            } else if (attempt.state == CancelState.SENT || attempt.state == CancelState.ALREADY_PENDING) {
                attempt.state = CancelState.FAILED; // Confirmed reject/working result, never automatic retry.
            }
        }
    }
    private boolean incompleteCancels() { return cancels.values().stream().anyMatch(a -> a.state != CancelState.COMPLETE); }
    private int queued() { return ordinary.size() + urgent.size(); }
    private void expire(Deque<Queued> queue) {
        var iterator = queue.iterator();
        long now = clock.getAsLong();
        while (iterator.hasNext()) {
            var item = iterator.next();
            if (now >= item.command().deadlineNanos()) { iterator.remove(); drop(item, EXPIRED); }
        }
    }
    private void dropAll(Deque<Queued> queue, GatewayDecision.Reason reason) {
        while (!queue.isEmpty()) drop(queue.removeFirst(), reason);
    }
    private void drop(Queued item, GatewayDecision.Reason reason) {
        risk.releaseIfSafe(item.reservation()); // Only this unsent queue item, never SENT/UNKNOWN exposure.
        decisions.put(item.command().command().requestId(), GatewayDecision.of(NOT_SENT, reason));
        if (item.command().command() instanceof OrderCommand.Cancel c) cancels.get(c.rootId()).state = CancelState.NOT_SENT;
    }
    private void suspend() {
        risk.killSwitch(true);
        if (state != State.RECONCILING || reconciled || completedResult != null) epoch = Math.incrementExact(epoch);
        state = State.RECONCILING; reconciled = false; connected = risk.connected();
        completedResult = null;
        if (killReason == null) killReason = KillReason.PROTOCOL;
        dropAll(ordinary, RECONCILING); dropAll(urgent, RECONCILING);
    }
}
