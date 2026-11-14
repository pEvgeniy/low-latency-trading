package org.hft.engine;

import org.hft.simulation.CanonicalSnapshotSerializer;
import org.hft.simulation.SimulationRuntimeAdapter;

import org.hft.gateway.GatewayControl;
import org.hft.gateway.GatewayStatus;
import org.hft.gateway.ReconciliationResult;
import org.hft.marketdata.itch.ItchSessionReceiver;
import org.hft.orderbook.BookSnapshot;
import org.hft.orders.ExecutionJournal;
import org.hft.orders.OrderCommand;
import org.hft.orders.OwnOrder;
import org.hft.risk.OrderGateway;
import org.hft.risk.RiskReservation;
import org.hft.risk.RiskSnapshot;
import org.hft.strategy.StrategySnapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** Runtime reducer; the client and every mutable trading component are private to its owner.
 * The SAME reducer runs offline replay. No I/O or historical state snapshot in apply().
 * Reconciliation is an explicit suspended maintenance phase, never ACTIVE hot path. */
final class EngineState {
    record Dispatch(EngineWire wire, OrderGateway.Outcome outcome) { }
    record Result(EngineLifecycle lifecycle, long sequence, BookSnapshot book, List<OwnOrder> orders,
                  List<ExecutionJournal.Entry> journal, StrategySnapshot accounting, RiskSnapshot risk,
                  GatewayStatus gateway, long duplicateReports, List<String> unresolved) {
        Result { orders = List.copyOf(orders); journal = List.copyOf(journal); unresolved = List.copyOf(unresolved); }
        String checksum() {
            return CanonicalSnapshotSerializer.sha256(CanonicalSnapshotSerializer.serialize(this, name -> switch (name) {
                case "org.hft.engine.EngineState$Result" -> "org.hft.simulation.EngineState$Result";
                case "org.hft.engine.EngineLifecycle" -> "org.hft.simulation.EngineLifecycle";
                default -> name;
            }));
        }
    }
    private final Thread owner = Thread.currentThread();
    private final SimulationRuntimeAdapter.Client client;
    private final Function<EngineWire, OrderGateway.Outcome> transport;
    private final List<Dispatch> dispatches = new ArrayList<>();
    private EngineLifecycle lifecycle = EngineLifecycle.STARTING;
    private long now, sequence, recoveryId;
    private boolean recovered, marketSynchronized;

    EngineState(Function<EngineWire, OrderGateway.Outcome> transport) {
        this.transport = transport;
        client = new SimulationRuntimeAdapter.Client(reservation -> {
            assertOwner();
            reservation.verifyDispatch();
            if (lifecycle != EngineLifecycle.ACTIVE && !(reservation.command() instanceof OrderCommand.Cancel))
                return OrderGateway.Outcome.DEFINITELY_NOT_SENT;
            return send(new EngineWire.Command(reservation.command()));
        }, () -> now);
        client.tradingReady(false);
        client.disconnect();
        client.pauseOwnReports();
        marketSynchronized = client.marketReady();
    }
    void assertOwner() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Trading Engine owner thread required");
    }
    EngineLifecycle lifecycle() { assertOwner(); return lifecycle; }
    long sequence() { assertOwner(); return sequence; }
    boolean recovered() { assertOwner(); return recovered; }
    List<Dispatch> dispatches() { assertOwner(); return List.copyOf(dispatches); }
    // Cache only on feed/recovery boundaries: idle telemetry must not materialize the live L3/L2.
    boolean marketReady() { assertOwner(); return marketSynchronized; }
    private OrderGateway.Outcome send(EngineWire wire) {
        var result = transport.apply(wire);
        dispatches.add(new Dispatch(wire, result));
        return result;
    }
    List<Dispatch> apply(long engineSequence, long logicalNanos, EngineEvent event) {
        assertOwner();
        if (engineSequence != sequence + 1 || logicalNanos < now) throw new IllegalArgumentException("engine ordering");
        sequence = engineSequence; now = logicalNanos; dispatches.clear();
        switch (event) {
            case EngineEvent.Market m -> {
                client.market(m.packet(), ItchSessionReceiver.Feed.A);
                marketSynchronized = client.marketReady();
                if (!marketReady() && !(lifecycle == EngineLifecycle.RECOVERING && !recovered)) degrade();
            }
            case EngineEvent.Own o -> {
                client.own(o.sequence(), o.update());
                // Deliveries queued ahead of requested authority are buffered during recovery.
                // Their expected disconnected predicate must not invalidate that same recovery.
                if (client.reconciliationRequired() && !(lifecycle == EngineLifecycle.RECOVERING && !recovered)) degrade();
            }
            case EngineEvent.External x -> {
                if (lifecycle == EngineLifecycle.STOPPING || lifecycle == EngineLifecycle.STOPPED || lifecycle == EngineLifecycle.FAILED)
                    throw new IllegalStateException("external input after stop");
                if (send(new EngineWire.External(x.command())) != OrderGateway.Outcome.SENT) degrade();
            }
            case EngineEvent.Recovery r -> {
                if (lifecycle != EngineLifecycle.RECOVERING || r.requestId() != recoveryId) break; // Reject stale authority.
                for (var packet : r.market()) client.market(packet, ItchSessionReceiver.Feed.B);
                marketSynchronized = client.marketReady();
                client.reconnect();
                long epoch = client.beginReconciliation();
                recovered = marketReady() && client.reconcile(new ReconciliationResult(epoch, true, r.authority()), r.own(), r.nextOwn());
                client.tradingReady(recovered);
                if (!recovered) degrade();
            }
            case EngineEvent.Control c -> control(c);
        }
        if (lifecycle == EngineLifecycle.ACTIVE && client.reconciliationRequired()) degrade();
        return List.copyOf(dispatches);
    }
    private void control(EngineEvent.Control c) {
        switch (c.action()) {
            case START -> {
                if (lifecycle != EngineLifecycle.STARTING) throw new IllegalStateException("already started");
                lifecycle = EngineLifecycle.RECOVERING;
            }
            case RESTART -> {
                lifecycle = EngineLifecycle.RECOVERING; recovered = false;
                client.tradingReady(false); client.disconnect();
                client.pauseOwnReports();
            }
            case EVALUATE -> { if (lifecycle == EngineLifecycle.ACTIVE) client.evaluate(); }
            case RECOVER -> {
                if (lifecycle == EngineLifecycle.STOPPING || lifecycle == EngineLifecycle.STOPPED || lifecycle == EngineLifecycle.FAILED) break;
                lifecycle = EngineLifecycle.RECOVERING; recovered = false;
                client.tradingReady(false); client.disconnect();
                client.pauseOwnReports();
                recoveryId = Math.incrementExact(recoveryId);
                if (send(new EngineWire.Recover(recoveryId)) != OrderGateway.Outcome.SENT) degrade();
            }
            case AUTHORIZE -> {
                if (lifecycle == EngineLifecycle.RECOVERING && recovered && marketReady()
                        && c.authorized() && !c.operator().isBlank()
                        && client.reset(new GatewayControl.ResetAuthorization(c.operator(), true))) lifecycle = EngineLifecycle.ACTIVE;
            }
            case KILL -> {
                if (lifecycle == EngineLifecycle.STOPPING || lifecycle == EngineLifecycle.STOPPED || lifecycle == EngineLifecycle.FAILED) break;
                lifecycle = EngineLifecycle.DEGRADED; recovered = false;
                client.kill();
            }
            case GAP, EXECUTION_LOSS -> degrade();
            case STOP -> {
                lifecycle = EngineLifecycle.STOPPING; recovered = false;
                client.kill();
                client.tradingReady(false);
            }
            case TICK -> client.drain();
            case FINISH -> {
                if (lifecycle != EngineLifecycle.STOPPING) throw new IllegalStateException("finish before stop");
                lifecycle = EngineLifecycle.STOPPED;
            }
            case FAILURE -> {
                client.tradingReady(false); client.disconnect();
                lifecycle = EngineLifecycle.FAILED; recovered = false;
            }
        }
    }
    private void degrade() {
        if (lifecycle != EngineLifecycle.STOPPING && lifecycle != EngineLifecycle.FAILED) lifecycle = EngineLifecycle.DEGRADED;
        recovered = false;
        client.tradingReady(false); client.disconnect();
        client.pauseOwnReports();
    }
    boolean settled() {
        assertOwner();
        // Shutdown maintenance only; never called by the ACTIVE hot path.
        return client.settled();
    }
    Result result() {
        assertOwner();
        var snapshot = client.snapshot();
        var orders = snapshot.orders();
        var risk = snapshot.risk();
        var unresolved = new ArrayList<String>();
        for (var o : orders) if (!o.terminal() || o.pending().isPresent() || o.reconciliationRequired()) unresolved.add(o.rootId());
        risk.reservations().forEach((id, state) -> {
            if (state == RiskReservation.State.UNKNOWN || state == RiskReservation.State.RESERVED) unresolved.add("reservation:" + id + ":" + state);
        });
        unresolved.sort(String::compareTo);
        return new Result(lifecycle, sequence, snapshot.book(), orders, snapshot.journal(), snapshot.accounting(), risk,
                snapshot.gateway(), snapshot.duplicateReports(), unresolved);
    }
}
