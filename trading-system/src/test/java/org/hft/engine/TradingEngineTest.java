package org.hft.engine;

import org.hft.simulation.SimulationRuntimeAdapter;

import org.hft.matching.*;
import org.hft.orders.*;
import org.hft.risk.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class TradingEngineTest {
    @TempDir Path temp;
    @Test void journalV1BeforePackageMoveReplaysAndReencodesIdentically() throws Exception {
        Path legacy = temp.resolve("legacy.llt");
        try (var input = getClass().getResourceAsStream("legacy-runtime-v1.llt")) {
            assertNotNull(input);
            Files.copy(input, legacy);
        }
        var summary = EngineReplay.inspect(legacy);
        assertTrue(summary.clean());
        assertTrue(summary.executionJournalConsistent());
        assertEquals(4, summary.position());
        assertEquals(-79984, summary.cash());
        assertEquals("2e9286c54cc40572679cea60c0f01d962382aaa3510ffc8d38572200bd8b7ba7", summary.checksum());
        var history = EngineJournal.read(legacy);
        Path rewritten = temp.resolve("rewritten.llt");
        try (var writer = new EngineJournal.Writer(rewritten)) {
            for (var entry : history.entries()) writer.append(entry);
            writer.finish(history.entries().size(), summary.checksum());
        }
        assertArrayEquals(Files.readAllBytes(legacy), Files.readAllBytes(rewritten));
    }
    private static EngineEvent.Control control(EngineEvent.Action action) { return new EngineEvent.Control(action); }
    /** Scripted handoffs use real client/exchange components and explicit, replayable owner order. */
    private static final class Harness {
        final ArrayDeque<EngineWire> outbound = new ArrayDeque<>();
        final ArrayDeque<EngineEvent> ingress = new ArrayDeque<>();
        final List<EngineJournal.Entry> history = new ArrayList<>();
        OrderGateway.Outcome outcome = OrderGateway.Outcome.SENT;
        boolean dropMarket;
        final SimulationRuntimeAdapter.Exchange exchange = new SimulationRuntimeAdapter.Exchange(new FifoAllocationPolicy(), p -> {
            for (var m : p.market()) {
                if (dropMarket) { dropMarket = false; continue; }
                ingress.add(new EngineEvent.Market(m));
            }
            for (var o : p.own()) ingress.add(new EngineEvent.Own(o.sequence(), o.update()));
        });
        final EngineState state = new EngineState(wire -> {
            if (outcome != OrderGateway.Outcome.DEFINITELY_NOT_SENT) outbound.add(wire);
            return outcome;
        });
        void apply(EngineEvent event) {
            long next = state.sequence() + 1;
            var outputs = state.apply(next, next * 1000, event);
            history.add(new EngineJournal.Entry(next, next * 1000, event, outputs, false));
        }
        void pump() {
            while (!outbound.isEmpty() || !ingress.isEmpty()) {
                if (!outbound.isEmpty()) {
                    switch (outbound.removeFirst()) {
                        case EngineWire.Command c -> exchange.receive(c.command());
                        case EngineWire.External x -> exchange.external(x.command());
                        case EngineWire.Recover r -> ingress.add(new EngineEvent.Recovery(r.requestId(),
                                exchange.replay(1, Math.toIntExact(exchange.heartbeat().sequence() - 1)), exchange.ownArchive(), exchange.authority(), exchange.nextOwnSequence()));
                    }
                }
                while (!ingress.isEmpty()) apply(ingress.removeFirst());
            }
        }
        void external(long id, MatchingOrder.Side side, long price, long qty) {
            apply(new EngineEvent.External(new MatchingCommand.NewOrder("EXT" + id, id, "EXT", side, price, qty))); pump();
        }
        void recover() { apply(control(EngineEvent.Action.RECOVER)); pump(); }
        void authorize(boolean authorized) { apply(new EngineEvent.Control(EngineEvent.Action.AUTHORIZE, "test-operator", authorized)); }
        void active() {
            apply(control(EngineEvent.Action.START));
            external(1, MatchingOrder.Side.BUY, 9990, 10000);
            external(2, MatchingOrder.Side.SELL, 10010, 10000);
            recover(); authorize(true);
            assertEquals(EngineLifecycle.ACTIVE, state.lifecycle());
        }
        void quote() { apply(control(EngineEvent.Action.EVALUATE)); pump(); }
        Path persist(Path path) throws Exception {
            try (var writer = new EngineJournal.Writer(path)) {
                for (var e : history) writer.append(e);
                writer.finish(history.size(), state.result().checksum());
            }
            return path;
        }
    }
    @Test void startupRequiresBothRecoveryAndExplicitAuthorization() {
        assertThrows(IllegalArgumentException.class, () -> new EngineEvent.External(
                new MatchingCommand.NewOrder("BYPASS", 10, "MM", MatchingOrder.Side.BUY, 9990, 1)));
        var h = new Harness();
        h.apply(control(EngineEvent.Action.START));
        h.apply(control(EngineEvent.Action.EVALUATE)); h.authorize(true);
        assertTrue(h.outbound.isEmpty());
        assertEquals(EngineLifecycle.RECOVERING, h.state.lifecycle());
        h.external(1, MatchingOrder.Side.BUY, 9990, 10000); h.external(2, MatchingOrder.Side.SELL, 10010, 10000);
        h.authorize(true); assertEquals(EngineLifecycle.RECOVERING, h.state.lifecycle());
        h.recover(); h.authorize(false); assertEquals(EngineLifecycle.RECOVERING, h.state.lifecycle());
        h.authorize(true); assertEquals(EngineLifecycle.ACTIVE, h.state.lifecycle());
    }
    @Test void tradingComponentsRejectForeignOwnerBeforeMutation() throws Exception {
        var h = new Harness(); h.active(); var before = h.state.result();
        var error = new AtomicReference<Throwable>();
        var foreign = new Thread(() -> {
            try { h.state.apply(h.state.sequence() + 1, 100_000, control(EngineEvent.Action.KILL)); }
            catch (Throwable e) { error.set(e); }
        });
        foreign.start(); foreign.join(2000);
        assertInstanceOf(IllegalStateException.class, error.get());
        assertEquals(before, h.state.result());
    }
    @Test void duplicateRealMatchingExecutionDoesNotChangeAccounting() {
        var h = new Harness(); h.active(); h.quote(); h.external(3, MatchingOrder.Side.SELL, 9980, 4);
        var before = h.state.result();
        var delivery = h.exchange.ownArchive().stream().filter(d -> d.update().kind() == OrderUpdate.Kind.FILL).findFirst().orElseThrow();
        h.apply(new EngineEvent.Own(delivery.sequence(), delivery.update()));
        assertEquals(before.accounting(), h.state.result().accounting());
        assertEquals(before.risk(), h.state.result().risk());
        assertEquals(1, h.state.result().duplicateReports());
        assertEquals(4, before.accounting().position());
    }
    @Test void actualMarketGapBlocksDispatchUntilRecoveryAndAuthorization() {
        var h = new Harness(); h.active(); h.quote();
        h.dropMarket = true; h.external(3, MatchingOrder.Side.BUY, 9800, 10); h.external(4, MatchingOrder.Side.BUY, 9790, 10);
        assertEquals(EngineLifecycle.DEGRADED, h.state.lifecycle());
        int dispatched = h.history.stream().mapToInt(e -> e.dispatches().size()).sum();
        h.apply(control(EngineEvent.Action.EVALUATE));
        assertEquals(dispatched, h.history.stream().mapToInt(e -> e.dispatches().size()).sum());
        h.recover(); assertEquals(EngineLifecycle.RECOVERING, h.state.lifecycle());
        h.authorize(true); assertEquals(EngineLifecycle.ACTIVE, h.state.lifecycle());
        assertEquals(h.exchange.book(), h.state.result().book());
    }
    @Test void unknownSendRetainsExposureAndReconcilesWithRealExchange() {
        var h = new Harness(); h.active(); h.outcome = OrderGateway.Outcome.UNKNOWN;
        h.apply(control(EngineEvent.Action.EVALUATE));
        var unknown = h.state.result();
        assertEquals(EngineLifecycle.DEGRADED, unknown.lifecycle());
        assertTrue(unknown.risk().reservations().containsValue(RiskReservation.State.UNKNOWN));
        assertTrue(unknown.risk().global().outstandingNotional() > 0);
        assertFalse(unknown.unresolved().isEmpty());
        h.outcome = OrderGateway.Outcome.SENT; h.pump(); h.recover();
        assertEquals(EngineLifecycle.RECOVERING, h.state.lifecycle());
        h.authorize(true); assertEquals(EngineLifecycle.ACTIVE, h.state.lifecycle());
    }
    @Test void outboundFullIsProvablyNotSentAndReleasesOnlyUnsentExposure() {
        var h = new Harness(); h.active(); h.outcome = OrderGateway.Outcome.DEFINITELY_NOT_SENT;
        h.apply(control(EngineEvent.Action.EVALUATE));
        assertTrue(h.outbound.isEmpty());
        assertEquals(0, h.state.result().risk().global().outstandingNotional());
        assertFalse(h.state.result().risk().reservations().containsValue(RiskReservation.State.UNKNOWN));
        assertTrue(h.state.result().risk().reservations().containsValue(RiskReservation.State.NOT_SENT));
    }
    @Test void killBlocksNewCommandsAndDoesNotReleasePendingReservations() {
        var h = new Harness(); h.active(); h.apply(control(EngineEvent.Action.EVALUATE));
        var pending = h.state.result();
        assertTrue(pending.orders().stream().anyMatch(o -> o.pending().isPresent()));
        h.apply(control(EngineEvent.Action.KILL)); h.apply(control(EngineEvent.Action.EVALUATE));
        assertEquals(pending.risk().global(), h.state.result().risk().global());
        assertTrue(h.history.getLast().dispatches().isEmpty());
        assertEquals(EngineLifecycle.DEGRADED, h.state.lifecycle());
    }
    @Test void ingressOverflowIncidentsCannotLeaveActiveOrAuthorizeWithoutRecovery() {
        for (var loss : List.of(EngineEvent.Action.GAP, EngineEvent.Action.EXECUTION_LOSS)) {
            var h = new Harness(); h.active(); h.quote(); var reserve = h.state.result().risk().global();
            h.apply(control(loss)); h.authorize(true); h.apply(control(EngineEvent.Action.EVALUATE));
            assertEquals(EngineLifecycle.DEGRADED, h.state.lifecycle());
            assertEquals(reserve, h.state.result().risk().global());
            assertTrue(h.history.getLast().dispatches().isEmpty());
        }
    }
    @Test void staleRecoveryAndRecoveryAfterKillCannotOpenGate() {
        var h = new Harness(); h.active();
        h.apply(control(EngineEvent.Action.RECOVER));
        var first = (EngineWire.Recover) h.outbound.removeFirst();
        h.apply(control(EngineEvent.Action.RECOVER));
        var second = (EngineWire.Recover) h.outbound.removeFirst();
        var packets = h.exchange.replay(1, Math.toIntExact(h.exchange.heartbeat().sequence() - 1));
        h.apply(new EngineEvent.Recovery(first.requestId(), packets, h.exchange.ownArchive(), h.exchange.authority(), h.exchange.nextOwnSequence()));
        h.authorize(true); assertFalse(h.state.recovered()); assertEquals(EngineLifecycle.RECOVERING, h.state.lifecycle());
        h.apply(control(EngineEvent.Action.KILL));
        h.apply(new EngineEvent.Recovery(second.requestId(), packets, h.exchange.ownArchive(), h.exchange.authority(), h.exchange.nextOwnSequence()));
        h.authorize(true); assertEquals(EngineLifecycle.DEGRADED, h.state.lifecycle());
    }
    @Test void recoveryAcceptsInFlightReportsAndGapAheadOfItsAuthorityBoundary() {
        var h = new Harness(); h.active();
        h.apply(control(EngineEvent.Action.EVALUATE)); // Commands queued, acknowledgements still in flight.
        h.dropMarket = true;
        h.apply(new EngineEvent.External(new MatchingCommand.NewOrder("INFLIGHT1", 3, "EXT", MatchingOrder.Side.BUY, 9800, 10)));
        h.apply(new EngineEvent.External(new MatchingCommand.NewOrder("INFLIGHT2", 4, "EXT", MatchingOrder.Side.BUY, 9790, 10)));
        h.apply(control(EngineEvent.Action.RECOVER));
        h.pump();
        assertEquals(EngineLifecycle.RECOVERING, h.state.lifecycle());
        assertTrue(h.state.recovered());
        h.authorize(true); assertEquals(EngineLifecycle.ACTIVE, h.state.lifecycle());
        assertEquals(h.exchange.book(), h.state.result().book());
        assertTrue(h.state.result().orders().stream().noneMatch(o -> o.pending().isPresent()));
    }
    @Test void replayRejectsReorderedMultiSourceInputsAndChangedDispatchOutcomes() {
        var h = new Harness(); h.active(); h.quote();
        var entries = new ArrayList<>(h.history);
        int lastOwn = entries.size() - 1;
        while (!(entries.get(lastOwn).event() instanceof EngineEvent.Own)) lastOwn--;
        var original = entries.get(lastOwn);
        // Removing a causally necessary ACK changes pending/risk/journal state.
        entries.set(lastOwn, new EngineJournal.Entry(original.sequence(), original.nanos(), control(EngineEvent.Action.TICK), original.dispatches(), false));
        var reordered = entries;
        assertThrows(IllegalStateException.class, () -> EngineJournal.replay(new EngineJournal.History(reordered, true, h.state.result().checksum())));
        entries = new ArrayList<>(h.history);
        int at = entries.size() - 1; while (entries.get(at).dispatches().isEmpty()) at--;
        var e = entries.get(at);
        var outputs = new ArrayList<>(e.dispatches());
        var dispatch = outputs.getLast();
        outputs.set(outputs.size() - 1, new EngineState.Dispatch(dispatch.wire(), OrderGateway.Outcome.DEFINITELY_NOT_SENT));
        entries.set(at, new EngineJournal.Entry(e.sequence(), e.nanos(), e.event(), outputs, false));
        var changed = entries;
        assertThrows(IllegalStateException.class, () -> EngineJournal.replay(new EngineJournal.History(changed, true, h.state.result().checksum())));
    }
    @Test void multisourceHistoryRoundTripsAndDetectsCorruptionAndTruncation() throws Exception {
        var h = new Harness(); h.active(); h.quote(); h.external(3, MatchingOrder.Side.SELL, 9980, 4);
        h.apply(control(EngineEvent.Action.STOP)); h.pump(); h.apply(control(EngineEvent.Action.FINISH));
        var path = h.persist(temp.resolve("history.llt"));
        var history = EngineJournal.read(path);
        assertTrue(history.clean()); assertEquals(h.history, history.entries());
        assertEquals(h.state.result(), EngineJournal.replay(history).result());
        assertEquals(h.state.result().checksum(), EngineJournal.replay(history).result().checksum());
        var bytes = Files.readAllBytes(path); bytes[20] ^= 1;
        var bad = temp.resolve("corrupt.llt"); Files.write(bad, bytes);
        assertThrows(java.io.IOException.class, () -> EngineJournal.read(bad));
        bytes = Files.readAllBytes(path); Files.write(temp.resolve("torn.llt"), Arrays.copyOf(bytes, bytes.length - 3));
        var torn = EngineJournal.read(temp.resolve("torn.llt")); assertFalse(torn.clean());
        assertEquals(h.state.result(), EngineJournal.replay(torn).result());
        assertThrows(java.io.IOException.class, () -> new TradingEngine(EngineConfiguration.defaults(temp.resolve("refused.llt")), temp.resolve("torn.llt")));
        assertThrows(java.io.IOException.class, () -> new EngineJournal.Writer(path));
    }
    @Test void unresolvedShutdownSurvivesRealRuntimeRestartBehindRecoveryGate() throws Exception {
        var h = new Harness(); h.active(); h.outcome = OrderGateway.Outcome.UNKNOWN;
        h.apply(control(EngineEvent.Action.EVALUATE)); h.apply(control(EngineEvent.Action.STOP)); h.apply(control(EngineEvent.Action.FINISH));
        var before = h.state.result(); assertFalse(before.unresolved().isEmpty());
        var source = h.persist(temp.resolve("unresolved.llt"));
        assertEquals(before, EngineJournal.replay(EngineJournal.read(source)).result());
        var engine = new TradingEngine(new EngineConfiguration(64, 4096, 8, 50_000, 50, temp.resolve("resumed.llt")), source);
        try {
            waitFor(() -> engine.view().lifecycle() == EngineLifecycle.RECOVERING, "restart recovery gate");
            engine.evaluate().get(5, TimeUnit.SECONDS);
            assertEquals(0, engine.view().outboundAccepted());
            engine.requestStop();
            var report = engine.await(Duration.ofSeconds(5));
            assertEquals(EngineLifecycle.STOPPED, report.lifecycle());
            assertEquals(before.unresolved(), report.unresolved());
            var replay = EngineJournal.replay(EngineJournal.read(temp.resolve("resumed.llt"))).result();
            assertEquals(before.risk().global(), replay.risk().global());
        } finally { assertThrows(IllegalStateException.class, engine::close); }
    }
    @Test void runningThreadsRecoverTradeShutdownAndReplay() throws Exception {
        var path = temp.resolve("runtime.llt");
        var engine = new TradingEngine(EngineConfiguration.defaults(path));
        try {
            waitFor(() -> engine.view().lifecycle() == EngineLifecycle.RECOVERING, "start");
            assertNotEquals(Thread.currentThread().threadId(), engine.view().ownerThread());
            engine.external(new MatchingCommand.NewOrder("B", 1, "EXT", MatchingOrder.Side.BUY, 9990, 10000)).get(5, TimeUnit.SECONDS);
            engine.external(new MatchingCommand.NewOrder("A", 2, "EXT", MatchingOrder.Side.SELL, 10010, 10000)).get(5, TimeUnit.SECONDS);
            waitFor(() -> engine.view().marketApplied() == 2, "feed");
            recoverAndAuthorize(engine, "test");
            engine.evaluate().get(5, TimeUnit.SECONDS);
            waitFor(() -> engine.view().ownApplied() >= 2, "acks");
            engine.requestStop(); var report = engine.await(Duration.ofSeconds(8));
            assertEquals(EngineLifecycle.STOPPED, report.lifecycle()); assertTrue(report.unresolved().isEmpty());
            var history = EngineJournal.read(path); assertTrue(history.clean());
            assertEquals(report.checksum(), EngineJournal.replay(history).result().checksum());
            assertTrue(engine.evaluate().isCompletedExceptionally());
        } finally { engine.close(); }
    }
    static void recoverAndAuthorize(TradingEngine engine, String operator) throws Exception {
        engine.recover().get(5, TimeUnit.SECONDS);
        waitFor(() -> engine.view().recovered(), "market recovery + own-order reconciliation");
        if (engine.view().lifecycle() != EngineLifecycle.RECOVERING) throw new IllegalStateException("automatic ACTIVE");
        engine.authorize(operator, true).get(5, TimeUnit.SECONDS);
        waitFor(() -> engine.view().lifecycle() == EngineLifecycle.ACTIVE, "authorized ACTIVE");
        System.out.println("ACTIVE: synchronized market + reconciled orders + authorization=" + operator);
    }
    static void waitFor(java.util.function.BooleanSupplier condition, String label) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= deadline) throw new IllegalStateException("timeout: " + label);
            java.util.concurrent.locks.LockSupport.parkNanos(100_000);
        }
    }
}
