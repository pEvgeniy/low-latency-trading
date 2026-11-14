package org.hft.simulation;

import org.hft.gateway.GatewayControl;
import org.hft.gateway.KillReason;
import org.hft.gateway.ReconciliationResult;
import org.hft.marketdata.MatchingMarketData;
import org.hft.marketdata.itch.ItchSessionReceiver;
import org.hft.matching.MatchingCommand;
import org.hft.matching.MatchingOrder;
import org.hft.orderbook.L2Projection;
import org.hft.orders.ExecutionJournal;
import org.hft.orders.OrderCommand;
import org.hft.orders.OwnOrder;
import org.hft.risk.OrderGateway;
import org.hft.risk.RiskReservation;

import java.util.ArrayList;
import java.util.List;
import java.util.NavigableMap;
import java.util.SplittableRandom;
import java.util.TreeMap;

import static org.hft.simulation.DeterministicFaultInjector.Action;
import static org.hft.simulation.DeterministicFaultInjector.Rule;
import static org.hft.simulation.DeterministicFaultInjector.Stream;
import static org.hft.simulation.SimulationEvent.Kind;

/**
 * One JVM, one caller thread. All cross-boundary deliveries are scheduled, never recursive callbacks.
 */
public final class TradingSimulation {
    final SimulationScheduler<SimulationEvent> scheduler;
    final SimulatedExchange exchange;
    final SimulatedTradingClient client;
    private final SimulationConfiguration configuration;
    private final DeterministicFaultInjector faults;
    private final NavigableMap<String, Long> counters = new TreeMap<>();
    private long ownDeliveryTime, commandDelay = 3;
    private boolean holdOwn;
    private boolean unknownNext;
    private long owner = -1;

    public TradingSimulation(SimulationConfiguration configuration) {
        this(configuration, defaultRules(configuration));
    }

    public TradingSimulation(SimulationConfiguration configuration, List<Rule> rules) {
        this.configuration = configuration;
        faults = new DeterministicFaultInjector(rules);
        scheduler = new SimulationScheduler<>(configuration.queueCapacity(), configuration.eventLimit());
        exchange = new SimulatedExchange(configuration.allocation(), this::publish);
        client = new SimulatedTradingClient(this::send, scheduler::now, 4096);
    }

    private static List<Rule> defaultRules(SimulationConfiguration c) {
        if (!c.faults()) return List.of();
        long offset = Math.floorMod(c.seed(), 3);
        return List.of(new Rule(Stream.MARKET_DATA, 10 + offset, Action.DROP, 0),
                new Rule(Stream.MARKET_DATA, 20 + offset, Action.DELAY, 10),
                new Rule(Stream.MARKET_DATA, 30 + offset, Action.DUPLICATE, 0),
                new Rule(Stream.OWN_EXECUTION, 4, Action.DUPLICATE, 0),
                new Rule(Stream.COMMAND, 12, Action.SEND_OUTCOME_UNKNOWN, 0));
    }

    private void assertOwner() {
        long current = Thread.currentThread().threadId();
        if (owner == -1) owner = current;
        if (owner != current) throw new IllegalStateException("simulation is single-owner");
    }

    private void count(String name) {
        counters.merge(name, 1L, Math::addExact);
    }

    void schedule(SimulationEvent event, long time) {
        assertOwner();
        try {
            scheduler.schedule(event, event.getClass().getSimpleName(), correlation(event), time);
        } catch (RuntimeException failure) {
            count("schedulerFailures");
            // Fail closed without attempting to enqueue emergency work into a failed/full queue.
            if (client != null) {
                client.risk.tradingReady(false);
                client.gateway.onTransportDisconnected();
            }
            throw failure;
        }
    }

    private static String correlation(SimulationEvent e) {
        return switch (e) {
            case SimulationEvent.External x -> x.command().requestId();
            case SimulationEvent.Dispatch d -> d.command().requestId();
            case SimulationEvent.Market m -> m.packet().session() + "/" + m.packet().sequence();
            case SimulationEvent.Own o -> o.sequence() + "/" + o.update().eventId();
            case SimulationEvent.Control c -> c.kind().name();
            case SimulationEvent.Step s -> Integer.toString(s.index());
            default -> "";
        };
    }

    private OrderGateway.Outcome send(RiskReservation reservation) {
        reservation.verifyDispatch();
        assertOwner();
        var rule = faults.next(Stream.COMMAND);
        var command = reservation.command();
        if (rule.action() == Action.DROP) {
            count("notSent");
            return OrderGateway.Outcome.DEFINITELY_NOT_SENT;
        }
        schedule(new SimulationEvent.Dispatch(command), scheduler.after(Math.addExact(commandDelay, rule.delay())));
        count(command instanceof OrderCommand.Cancel ? "cancelDispatch" : "riskIncreasingDispatch");
        if (unknownNext || rule.action() == Action.SEND_OUTCOME_UNKNOWN || rule.action() == Action.DISCONNECT) {
            unknownNext = false;
            holdOwn = true;
            count("unknownSend");
            return OrderGateway.Outcome.UNKNOWN;
        }
        if (rule.action() == Action.DUPLICATE)
            schedule(new SimulationEvent.Dispatch(command), scheduler.after(Math.addExact(commandDelay, rule.delay() + 1)));
        return OrderGateway.Outcome.SENT;
    }

    private void publish(SimulatedExchange.Publication publication) {
        scheduleMarketDataDeliveries(publication.market());
        scheduleOwnReportDeliveries(publication.own());
    }

    private void scheduleMarketDataDeliveries(List<SyntheticItch.Packet> packets) {
        for (var packet : packets) {
            var rule = faults.next(Stream.MARKET_DATA);
            count("marketPublished");
            if (rule.action() == Action.DROP) {
                count("marketDropped");
                continue;
            }
            if (rule.action() == Action.DISCONNECT) {
                control(Kind.DISCONNECT, scheduler.after(0));
                count("disconnectFault");
                continue;
            }
            long time = scheduler.after(Math.addExact(configuration.marketDelay(), rule.delay()));
            schedule(new SimulationEvent.Market(packet, ItchSessionReceiver.Feed.A), time);
            if (rule.action() == Action.DUPLICATE) {
                schedule(new SimulationEvent.Market(packet, ItchSessionReceiver.Feed.B), time);
                count("marketDuplicated");
            }
            if (rule.action() == Action.DELAY) count("marketDelayed");
        }
    }

    private void scheduleOwnReportDeliveries(List<SimulatedExchange.OwnDelivery> reports) {
        for (var own : reports) {
            var rule = faults.next(Stream.OWN_EXECUTION);
            count("ownPublished");
            if (holdOwn || rule.action() == Action.DROP) {
                count("ownHeldOrDropped");
                continue;
            }
            if (rule.action() == Action.DISCONNECT) {
                holdOwn = true;
                control(Kind.DISCONNECT, scheduler.after(0));
                continue;
            }
            long time = Math.max(ownDeliveryTime, scheduler.after(Math.addExact(configuration.ownDelay(), rule.delay())));
            ownDeliveryTime = time;
            schedule(new SimulationEvent.Own(own.sequence(), own.update()), time);
            if (rule.action() == Action.DUPLICATE) {
                schedule(new SimulationEvent.Own(own.sequence(), own.update()), time);
                count("ownDuplicated");
            }
        }
    }

    public void drain() {
        drain(Integer.MAX_VALUE);
    }

    public int drain(int max) {
        assertOwner();
        try {
            return scheduler.drain(max, event -> {
                handle(event.payload());
                count("events");
            });
        } catch (RuntimeException failure) {
            client.risk.tradingReady(false);
            client.gateway.onTransportDisconnected();
            throw failure;
        }
    }

    private void handle(SimulationEvent event) {
        switch (event) {
            case SimulationEvent.External x -> {
                exchange.external(x.command());
                count("externalCommands");
            }
            case SimulationEvent.Dispatch d -> exchange.receive(d.command());
            case SimulationEvent.Market m -> {
                client.market(m.packet(), m.feed());
                count("marketDelivered");
            }
            case SimulationEvent.Own o -> {
                client.own(o.sequence(), o.update());
                count("ownDelivered");
            }
            case SimulationEvent.Evaluate ignored -> {
                client.evaluate();
                count("evaluations");
            }
            case SimulationEvent.Step s -> step(s.index(), s.choice());
            case SimulationEvent.Control c -> controlNow(c.kind());
            case SimulationEvent.Bootstrap b -> client.rollover(b.session(), b.locate(), b.snapshot());
        }
    }

    void external(MatchingCommand command, long time) {
        schedule(new SimulationEvent.External(command), time);
    }

    void evaluate(long time) {
        schedule(new SimulationEvent.Evaluate(), time);
    }

    void control(Kind kind, long time) {
        schedule(new SimulationEvent.Control(kind), time);
    }

    void unknownNextSend() {
        unknownNext = true;
    }

    void commandDelay(long delay) {
        if (delay < 0) throw new IllegalArgumentException();
        commandDelay = delay;
    }

    private void controlNow(Kind kind) {
        switch (kind) {
            case HEARTBEAT ->
                    schedule(new SimulationEvent.Market(exchange.heartbeat(), ItchSessionReceiver.Feed.A), scheduler.after(1));
            case RECOVER_MARKET -> replayMissingMarketData();
            case DISCONNECT -> {
                holdOwn = true;
                client.gateway.onTransportDisconnected();
                count("disconnects");
            }
            case RECONNECT -> {
                client.gateway.onTransportReconnected();
                count("reconnects");
            }
            case KILL -> {
                client.gateway.activateKillSwitch(KillReason.OPERATOR);
                count("kills");
            }
            case RECONCILE_BAD -> verifyInconsistentReconciliationRejected();
            case RECONCILE_GOOD -> reconcileFromExchangeAuthority();
            case RESET -> {
                if (!client.gateway.reset(new GatewayControl.ResetAuthorization("simulation-operator", true)))
                    throw new IllegalStateException("authorized reset failed");
                count("authorizedResets");
            }
            case ROLLOVER -> scheduleSessionRollover();
            case SWITCH_SESSION -> {
                exchange.nextSession();
                schedule(new SimulationEvent.Bootstrap(exchange.session(), exchange.locate(), MatchingMarketData.project(exchange.engine.snapshot())), scheduler.after(0));
                count("sessionRollovers");
            }
            case CHECKPOINT -> {
                SimulationInvariantChecker.check(exchange, client);
                count("checkpoints");
            }
        }
    }

    private void replayMissingMarketData() {
        var request = client.market.reRequest();
        if (request.isPresent()) {
            var missing = request.orElseThrow();
            for (var packet : exchange.replay(missing.firstSequence(), missing.count()))
                schedule(new SimulationEvent.Market(packet, ItchSessionReceiver.Feed.B), scheduler.after(1));
            count("marketRecoveryRequests");
            control(Kind.RECOVER_MARKET, scheduler.after(2));
        }
    }

    private void verifyInconsistentReconciliationRejected() {
        long epoch = client.gateway.beginReconciliation();
        var before = client.quotes.snapshot();
        // A real incompatible CumQty authority, not just consistent=false.
        var bad = new ArrayList<>(exchange.authority());
        if (!bad.isEmpty()) {
            var order = bad.getFirst();
            bad.set(0, new ExecutionJournal.Reconciliation(order.rootId(), order.acceptedClOrdId(), order.exchangeOrderId(),
                    OwnOrder.Status.FILLED, order.orderQty(), Math.addExact(order.orderQty(), 1), 0, order.price()));
        }
        if (client.reconcile(new ReconciliationResult(epoch, !bad.isEmpty(), bad), List.of(), exchange.nextOwnSequence()))
            throw new IllegalStateException("bad reconciliation accepted");
        SimulationInvariantChecker.same("failed reconcile accounting atomicity", before, client.quotes.snapshot());
        if (client.gateway.status().tradingReady())
            throw new IllegalStateException("ready after failed reconciliation");
        count("reconciliationFailed");
    }

    private void reconcileFromExchangeAuthority() {
        long epoch = client.gateway.beginReconciliation();
        if (!client.reconcile(new ReconciliationResult(epoch, true, exchange.authority()), exchange.ownArchive(), exchange.nextOwnSequence()))
            throw new IllegalStateException("valid reconciliation failed at " + scheduler.now());
        if (client.gateway.status().tradingReady()) throw new IllegalStateException("automatic ACTIVE");
        holdOwn = false;
        count("reconciliationSucceeded");
    }

    private void scheduleSessionRollover() {
        var late = exchange.heartbeat();
        schedule(new SimulationEvent.Market(exchange.endSession(), ItchSessionReceiver.Feed.A), scheduler.after(1));
        control(Kind.SWITCH_SESSION, scheduler.after(2));
        schedule(new SimulationEvent.Market(late, ItchSessionReceiver.Feed.B), scheduler.after(10));
    }

    void seed(long bid, long ask) {
        external(new MatchingCommand.NewOrder("SEED-B", 1, "EXT", MatchingOrder.Side.BUY, bid, 1_000_000), scheduler.now());
        external(new MatchingCommand.NewOrder("SEED-A", 2, "EXT", MatchingOrder.Side.SELL, ask, 1_000_000), scheduler.now());
    }

    public SimulationSnapshot runReplay() {
        seed(9990, 10010);
        // Materialize all exogenous choices BEFORE the first strategy decision. No feedback consumes RNG.
        var random = new SplittableRandom(configuration.seed());
        for (int i = 0; i < configuration.steps(); i++)
            schedule(new SimulationEvent.Step(i, random.nextInt(7)), Math.multiplyExact(i + 1L, 1_000_000_000L));
        long end = Math.multiplyExact(configuration.steps() + 2L, 1_000_000_000L);
        control(Kind.HEARTBEAT, end);
        control(Kind.RECOVER_MARKET, end + 10);
        control(Kind.RECONNECT, end + 100);
        control(Kind.RECONCILE_GOOD, end + 101);
        control(Kind.RESET, end + 102);
        // Mark the final delivered mid without creating an unprocessed command at snapshot time.
        evaluate(end + 103);
        control(Kind.CHECKPOINT, end + 1000);
        drain();
        return snapshot();
    }

    private void step(int index, int choice) {
        count("sourceSteps");
        long now = scheduler.now();
        int phase = index % 100;
        control(Kind.HEARTBEAT, now);
        switch (phase) {
            case 0 -> {
                external(new MatchingCommand.ReplaceOrder("B" + index, 1, "EXT", 9990 + choice - 3, 1_000_000), now);
                external(new MatchingCommand.ReplaceOrder("A" + index, 2, "EXT", 10010 + choice - 3, 1_000_000), now);
            }
            case 2, 4 -> {
                long id = 100_000 + index;
                external(new MatchingCommand.NewOrder("AG" + index, id, "EXT", phase == 2 ? MatchingOrder.Side.SELL : MatchingOrder.Side.BUY,
                        phase == 2 ? 9980 : 10020, 4 + choice), now);
            }
            case 6 ->
                    external(new MatchingCommand.NewOrder("D" + index, 10_000 + index, "EXT", MatchingOrder.Side.BUY, 9900, 50), now);
            case 7 ->
                    external(new MatchingCommand.ReplaceOrder("DR" + index, 10_000 + index - 1, "EXT", 9899, 40), now);
            case 8 -> external(new MatchingCommand.CancelOrder("DC" + index, 10_000 + index - 2, "EXT"), now);
            default -> evaluate(now + 2);
        }
        if (phase == 10) {
            control(Kind.HEARTBEAT, now + 20);
            control(Kind.RECOVER_MARKET, now + 30);
            // Operational readiness is restored only by the explicit reconciliation/reset control path.
            if (!client.gateway.status().tradingReady()) recoveryControls(now + 100);
        }
        if (configuration.faults() && index == 100) {
            unknownNextSend();
            holdOwn = true;
            control(Kind.DISCONNECT, now + 10);
            control(Kind.KILL, now + 11);
            control(Kind.RECONNECT, now + 20);
            control(Kind.RECONCILE_BAD, now + 30);
            control(Kind.RECONCILE_GOOD, now + 40);
            control(Kind.RESET, now + 50);
        }
        if (configuration.faults() && index == 200) {
            control(Kind.ROLLOVER, now + 10);
            recoveryControls(now + 100);
        }
    }

    private void recoveryControls(long start) {
        control(Kind.RECONNECT, start);
        control(Kind.RECONCILE_GOOD, start + 1);
        control(Kind.RESET, start + 2);
    }

    public SimulationSnapshot snapshot() {
        if (scheduler.hasNext()) throw new IllegalStateException("snapshot requires a drained delivery boundary");
        var reference = SimulationInvariantChecker.check(exchange, client);
        var all = new TreeMap<>(counters);
        all.put("processed", scheduler.processed());
        all.put("duplicateReports", client.duplicateReports);
        all.put("ignoredOldSession", client.ignoredOldSession);
        return new SimulationSnapshot(configuration, faults.rules(), exchange.trades(), MatchingMarketData.project(exchange.engine.snapshot()), client.book(),
                new L2Projection(client.book()).snapshot(), client.risk.orders(), client.risk.journal(), client.lastObservation(), client.quotes.snapshot(), reference,
                client.risk.snapshot(), client.gateway.status(), all, scheduler.now());
    }
}
