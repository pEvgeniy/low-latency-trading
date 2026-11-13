package org.hft.simulation;

import org.hft.gateway.GatewayCommand;
import org.hft.gateway.GatewayControl;
import org.hft.gateway.GatewayDecision;
import org.hft.marketdata.itch.ItchSessionReceiver;
import org.hft.matching.MatchingCommand;
import org.hft.matching.MatchingOrder;
import org.hft.orders.ExecutionJournal;
import org.hft.orders.OrderCommand;
import org.hft.orders.OrderLifecycleTracker;
import org.hft.orders.OrderUpdate;
import org.hft.orders.OwnOrder;
import org.hft.risk.OrderGateway;
import org.hft.risk.RiskReservation;
import org.hft.risk.RiskSnapshot;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.hft.simulation.DeterministicFaultInjector.Action;
import static org.hft.simulation.DeterministicFaultInjector.Rule;
import static org.hft.simulation.DeterministicFaultInjector.Stream;
import static org.hft.simulation.SimulationEvent.Kind;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TradingSimulationTest {
    private static SimulationConfiguration config(SimulationConfiguration.Policy policy) {
        return new SimulationConfiguration(2401, policy, false, 100, 1000, 20000, 1, 2);
    }

    private static TradingSimulation started(SimulationConfiguration.Policy policy) {
        var s = new TradingSimulation(config(policy));
        s.seed(9990, 10010);
        s.drain();
        s.evaluate(10);
        s.drain();
        return s;
    }

    private static TradingSimulation started() {
        return started(SimulationConfiguration.Policy.FIFO);
    }

    private static void aggress(TradingSimulation s, long id, MatchingOrder.Side side, long ticks, long qty, long time) {
        s.external(new MatchingCommand.NewOrder("EXT" + id, id, "EXT", side, ticks, qty), time);
    }

    private static RiskSnapshot.Exposure exposure(TradingSimulation s) {
        return s.client.risk.snapshot().positions().get(new RiskSnapshot.PositionKey("A", "TEST"));
    }

    private static void recover(TradingSimulation s, long time) {
        s.control(Kind.RECONNECT, time);
        s.control(Kind.RECONCILE_GOOD, time + 1);
        s.control(Kind.RESET, time + 2);
        s.drain();
    }

    @ParameterizedTest
    @EnumSource(SimulationConfiguration.Policy.class)
    void happyPathFullCycleWithIndependentBookAccountingAndRisk(SimulationConfiguration.Policy policy) {
        var s = started(policy);
        assertEquals(2, s.client.risk.orders().size());
        aggress(s, 100, MatchingOrder.Side.SELL, 9998, 4, 100);
        aggress(s, 101, MatchingOrder.Side.BUY, 10002, 4, 200);
        s.drain();
        var snapshot = s.snapshot();
        assertEquals(2, snapshot.reference().fillCount());
        assertEquals(0, snapshot.reference().position());
        assertEquals(32, snapshot.reference().cash());
        assertEquals(6, exposure(s).outstandingBuyQty());
        assertEquals(6, exposure(s).outstandingSellQty());
        assertEquals(snapshot.authoritative(), snapshot.reconstructed());
    }

    @ParameterizedTest
    @EnumSource(SimulationConfiguration.Policy.class)
    void adverseSelectionUsesDeliveredMarketAndPreservesLossThroughReconciliation(SimulationConfiguration.Policy policy) {
        var s = started(policy);
        aggress(s, 100, MatchingOrder.Side.SELL, 9998, 10, 100);
        s.drain();
        s.external(new MatchingCommand.ReplaceOrder("DOWN-B", 1, "EXT", 9970, 1_000_000), 200);
        s.external(new MatchingCommand.ReplaceOrder("DOWN-A", 2, "EXT", 9990, 1_000_000), 200);
        s.drain();
        s.evaluate(210);
        s.drain();
        assertEquals(10, s.client.quotes.snapshot().position());
        assertEquals(-199960, s.client.quotes.snapshot().cash());
        assertEquals(-360, s.client.quotes.snapshot().markToMarketPnL());
        assertEquals(1, s.client.quotes.snapshot().negativeMarkouts());
        var before = s.client.quotes.snapshot();
        s.control(Kind.DISCONNECT, 300);
        s.drain();
        recover(s, 400);
        assertEquals(before, s.client.quotes.snapshot());
        s.snapshot();
    }

    @ParameterizedTest
    @EnumSource(SimulationConfiguration.Policy.class)
    void directionalMarketAccumulatesInventoryAndSkewsQuotesUntilMaxPosition(SimulationConfiguration.Policy policy) {
        var s = started(policy);
        for (int i = 0; i < 12; i++) {
            long time = (i + 1L) * 1_000_000_000;
            var root = s.client.quotes.workingRoots().get(OwnOrder.Side.BUY);
            if (root != null) {
                var order = s.client.risk.order(root);
                if (!order.terminal())
                    aggress(s, 100 + i, MatchingOrder.Side.SELL, order.price().longValueExact(), order.leavesQty(), time);
            }
            s.external(new MatchingCommand.ReplaceOrder("DOWNB" + i, 1, "EXT", 9980 - i * 10, 1_000_000), time + 10);
            s.external(new MatchingCommand.ReplaceOrder("DOWNA" + i, 2, "EXT", 10000 - i * 10, 1_000_000), time + 10);
            for (int settle = 0; settle < 6; settle++) {
                s.evaluate(time + 20 + settle * 100_000_000L);
                s.drain();
            }
            s.snapshot();
        }
        assertEquals(100, s.client.quotes.snapshot().position());
        assertTrue(s.client.quotes.desired().bid().isEmpty());
        assertTrue(s.client.quotes.snapshot().markToMarketPnL() < 0);
        assertTrue(s.client.quotes.snapshot().negativeMarkouts() > 0);
        assertEquals(100, exposure(s).worstLong());
    }

    @Test
    void duplicateFillExercisesProductionDedupWithoutRepeatingAccounting() {
        // Own events 1/2 are accepts; event 3 is the first authoritative fill.
        var s = new TradingSimulation(config(SimulationConfiguration.Policy.FIFO), List.of(new Rule(Stream.OWN_EXECUTION, 3, Action.DUPLICATE, 0)));
        s.seed(9990, 10010);
        s.drain();
        s.evaluate(10);
        s.drain();
        aggress(s, 100, MatchingOrder.Side.SELL, 9998, 4, 100);
        s.drain();
        assertEquals(1, s.client.duplicateReports);
        assertEquals(4, s.client.quotes.snapshot().position());
        assertEquals(1, s.snapshot().reference().fillCount());
    }

    @Test
    void policiesProduceDifferentRealFillsWhenParticipantsCompeteAtSamePrice() {
        var fifo = started(SimulationConfiguration.Policy.FIFO);
        var pro = started(SimulationConfiguration.Policy.PRO_RATA);
        for (var s : List.of(fifo, pro)) {
            s.external(new MatchingCommand.NewOrder("COMPETITOR", 99, "EXT", MatchingOrder.Side.BUY, 9998, 30), 90);
            aggress(s, 100, MatchingOrder.Side.SELL, 9998, 8, 100);
            s.drain();
            s.snapshot();
        }
        assertEquals(8, fifo.client.quotes.snapshot().position());
        assertEquals(2, pro.client.quotes.snapshot().position());
    }

    @Test
    void pendingCancelLateMatchingFillReleasesOnlyCanceledRemainder() {
        var s = started();
        s.commandDelay(100);
        String root = s.client.quotes.workingRoots().get(OwnOrder.Side.BUY);
        assertEquals(GatewayDecision.Disposition.SENT, s.client.gateway.submit(new GatewayCommand("A", new OrderCommand.Cancel("C", root), Long.MAX_VALUE)).disposition());
        assertEquals(10, exposure(s).outstandingBuyQty());
        assertTrue(s.client.risk.order(root).pending().isPresent());
        aggress(s, 100, MatchingOrder.Side.SELL, 9998, 4, 50);
        s.drain(3);
        assertEquals(4, s.client.quotes.snapshot().position());
        assertEquals(6, exposure(s).outstandingBuyQty());
        assertTrue(s.client.risk.order(root).pending().isPresent());
        s.drain();
        assertEquals(OwnOrder.Status.CANCELED, s.client.risk.order(root).status());
        assertEquals(6, s.client.risk.order(root).canceledRemainder());
        assertEquals(0, exposure(s).outstandingBuyQty());
        s.snapshot();
    }

    @Test
    void replaceFillRacePreservesCumQtyAndReservesUntilAuthoritativeReplace() {
        var s = started();
        s.commandDelay(100);
        String root = s.client.quotes.workingRoots().get(OwnOrder.Side.BUY);
        assertEquals(GatewayDecision.Disposition.SENT, s.client.gateway.submit(new GatewayCommand("A",
                new OrderCommand.Replace("RACE-R", root, 6, BigDecimal.valueOf(9997)), Long.MAX_VALUE)).disposition());
        assertEquals(10, exposure(s).outstandingBuyQty());
        aggress(s, 100, MatchingOrder.Side.SELL, 9998, 4, 50);
        s.drain(3);
        assertEquals(4, s.client.risk.order(root).cumQty());
        assertEquals(6, exposure(s).outstandingBuyQty());
        s.drain();
        assertEquals(4, s.client.risk.order(root).cumQty());
        assertEquals(2, s.client.risk.order(root).leavesQty());
        assertEquals(2, exposure(s).outstandingBuyQty());
        assertEquals("RACE-R", s.client.risk.order(root).acceptedClOrdId());
        s.snapshot();
    }

    @Test
    void droppedTailHeartbeatBlocksRiskUntilReplayAndExplicitReset() {
        var s = new TradingSimulation(config(SimulationConfiguration.Policy.FIFO), List.of(new Rule(Stream.MARKET_DATA, 5, Action.DROP, 0)));
        s.seed(9990, 10010);
        s.drain();
        s.evaluate(10);
        s.drain();
        aggress(s, 100, MatchingOrder.Side.SELL, 9998, 4, 100);
        s.drain();
        s.control(Kind.HEARTBEAT, 110);
        s.drain();
        assertFalse(s.client.market.view().tradingReady());
        assertFalse(s.client.gateway.status().tradingReady());
        long sent = s.scheduler.processed();
        s.evaluate(120);
        s.drain();
        assertTrue(s.scheduler.processed() > sent);
        assertFalse(s.client.gateway.status().tradingReady());
        s.control(Kind.RECOVER_MARKET, 130);
        s.drain();
        assertTrue(s.client.market.view().tradingReady());
        assertFalse(s.client.gateway.status().tradingReady());
        recover(s, 150);
        s.snapshot();
    }

    @Test
    void delayReordersMarketPacketsButExistingRecoveryKeepsActiveBookTransactional() {
        var s = new TradingSimulation(config(SimulationConfiguration.Policy.FIFO), List.of(new Rule(Stream.MARKET_DATA, 1, Action.DELAY, 100)));
        s.seed(9990, 10010);
        s.drain(3);
        assertFalse(s.client.market.view().tradingReady());
        assertTrue(s.client.book().bids().isEmpty());
        s.drain();
        assertTrue(s.client.market.view().tradingReady());
        recover(s, 200);
        s.snapshot();
    }

    @Test
    void unknownAcceptedSendRetransmitsIdempotentlyThenPricedReconciliationRecoversCash() {
        var s = new TradingSimulation(config(SimulationConfiguration.Policy.FIFO));
        s.seed(9990, 10010);
        s.drain();
        s.unknownNextSend();
        s.evaluate(10);
        s.drain();
        assertEquals(10, exposure(s).outstandingBuyQty());
        assertTrue(s.client.risk.snapshot().reservations().containsValue(RiskReservation.State.UNKNOWN));
        var command = s.client.risk.journal().stream().filter(e -> e instanceof OrderCommand.New).map(e -> (OrderCommand.New) e).findFirst().orElseThrow();
        var before = s.exchange.engine.snapshot();
        s.schedule(new SimulationEvent.Dispatch(command), 20);
        s.drain();
        assertEquals(before, s.exchange.engine.snapshot());
        aggress(s, 100, MatchingOrder.Side.SELL, 9998, 4, 30);
        s.drain();
        assertEquals(0, s.client.quotes.snapshot().position());
        assertEquals(10, exposure(s).outstandingBuyQty());
        s.control(Kind.RECONNECT, 40);
        s.control(Kind.RECONCILE_BAD, 41);
        s.drain();
        assertFalse(s.client.gateway.status().tradingReady());
        assertEquals(10, exposure(s).outstandingBuyQty());
        assertEquals(0, s.client.quotes.snapshot().cash());
        s.control(Kind.RECONCILE_GOOD, 50);
        s.drain();
        assertEquals(4, s.client.quotes.snapshot().position());
        assertEquals(-79984, s.client.quotes.snapshot().cash());
        assertEquals(6, exposure(s).outstandingBuyQty());
        assertFalse(s.client.gateway.status().tradingReady());
        assertFalse(s.client.gateway.reset(new GatewayControl.ResetAuthorization("test", false)));
        s.control(Kind.RESET, 60);
        s.drain();
        s.snapshot();
        var recovered = s.client.quotes.snapshot();
        var fill = s.exchange.ownArchive().stream().filter(d -> d.update().kind() == OrderUpdate.Kind.FILL).findFirst().orElseThrow();
        s.schedule(new SimulationEvent.Own(fill.sequence(), fill.update()), 70);
        s.drain();
        assertEquals(recovered, s.client.quotes.snapshot());
    }

    @Test
    void killDropsQueuedNewsAndSendsPriorityCancelsWithoutFreeingPendingExposure() {
        var s = started();
        for (int i = 0; i < 5; i++)
            s.client.gateway.submit(new GatewayCommand("A", new OrderCommand.New("Q" + i, "TEST", OwnOrder.Side.BUY, 1, BigDecimal.valueOf(9900)), Long.MAX_VALUE));
        assertTrue(s.client.gateway.status().queued() > 0);
        s.drain();
        String root = s.client.quotes.workingRoots().get(OwnOrder.Side.BUY);
        s.client.gateway.submit(new GatewayCommand("A", new OrderCommand.Cancel("PC", root), Long.MAX_VALUE));
        assertTrue(s.client.risk.order(root).pending().isPresent());
        s.control(Kind.KILL, 30);
        aggress(s, 100, MatchingOrder.Side.SELL, 9998, 4, 31);
        s.drain();
        assertFalse(s.client.gateway.status().tradingReady());
        assertEquals(4, s.client.quotes.snapshot().position());
        assertFalse(s.client.gateway.submit(new GatewayCommand("A", new OrderCommand.New("AFTER", "TEST", OwnOrder.Side.BUY, 1, BigDecimal.valueOf(9900)), Long.MAX_VALUE)).disposition() == GatewayDecision.Disposition.SENT);
        s.scheduler.advanceTo(1_000_000_000);
        s.client.gateway.drain();
        s.drain();
        assertTrue(s.client.risk.orders().stream().filter(o -> !o.terminal()).count() < 5);
        recover(s, 2_000_000_000);
        s.snapshot();
    }

    @Test
    void sessionRolloverBootstrapsAndRejectsLateOldSessionWithoutChangingBook() {
        var s = started();
        s.control(Kind.ROLLOVER, 100);
        s.drain();
        assertEquals("SIM0000002", s.client.market.view().activeSession().orElseThrow());
        assertEquals(1, s.client.ignoredOldSession);
        assertFalse(s.client.gateway.status().tradingReady());
        recover(s, 200);
        s.snapshot();
    }

    @Test
    void schedulerOverflowFailsClosedAndRetainsMatchingOutboxPublication() {
        var c = new SimulationConfiguration(1, SimulationConfiguration.Policy.FIFO, false, 1, 1, 100, 1, 2);
        var s = new TradingSimulation(c);
        // One command emits multiple public events: replace existing occupied queue with an external batch.
        s.external(new MatchingCommand.NewOrder("A", 1, "EXT", MatchingOrder.Side.BUY, 9990, 100), 0);
        s.drain();
        s.external(new MatchingCommand.NewOrder("B", 2, "EXT", MatchingOrder.Side.SELL, 9990, 150), 10);
        assertThrows(IllegalStateException.class, s::drain);
        assertFalse(s.client.gateway.status().tradingReady());
        assertTrue(s.exchange.engine.publicationFailed());
        assertEquals(1, s.exchange.engine.pendingResults().size());
        assertEquals(50, s.exchange.engine.snapshot().asks().getFirst().totalQuantity());
    }

    @Test
    void recoveryOverflowNeverLeavesTradingReady() {
        var s = started();
        var client = new SimulatedTradingClient(r -> OrderGateway.Outcome.DEFINITELY_NOT_SENT, () -> 0, 1);
        var before = client.book();
        var a = SyntheticItch.packet("SIM0000001", 2, SyntheticItch.encode(new org.hft.orderbook.BookEvent.Add(90, org.hft.orderbook.Side.BUY, 10, 1), 7, 2));
        var b = SyntheticItch.packet("SIM0000001", 3, SyntheticItch.encode(new org.hft.orderbook.BookEvent.Add(91, org.hft.orderbook.Side.BUY, 10, 1), 7, 3));
        client.market(a, ItchSessionReceiver.Feed.A);
        assertThrows(IllegalArgumentException.class, () -> client.market(b, ItchSessionReceiver.Feed.A));
        assertFalse(client.gateway.status().tradingReady());
        assertEquals(before, client.book());
    }

    @Test
    void ownGapBlocksAndReconciliationResolvesMissingAcceptWithoutInventedFill() {
        var s = new TradingSimulation(config(SimulationConfiguration.Policy.FIFO), List.of(new Rule(Stream.OWN_EXECUTION, 1, Action.DROP, 0)));
        s.seed(9990, 10010);
        s.drain();
        s.evaluate(10);
        s.drain();
        assertFalse(s.client.gateway.status().tradingReady());
        assertEquals(10, exposure(s).outstandingBuyQty());
        recover(s, 100);
        s.snapshot();
    }

    @Test
    void independentLedgerDetectsConflictsAndCheckedBounds() {
        var e = new SimulatedExchange.Execution(1, 1, MatchingOrder.Side.BUY, 4, 100);
        assertEquals(new ReferenceAccountingLedger.Snapshot(4, -800, 4, 0, 1, -8), ReferenceAccountingLedger.calculate(List.of(e, e), 198));
        assertThrows(IllegalArgumentException.class, () -> ReferenceAccountingLedger.calculate(List.of(e, new SimulatedExchange.Execution(1, 1, MatchingOrder.Side.BUY, 5, 100)), 198));
        assertThrows(ArithmeticException.class, () -> ReferenceAccountingLedger.calculate(List.of(new SimulatedExchange.Execution(1, 1, MatchingOrder.Side.BUY, Long.MAX_VALUE, Long.MAX_VALUE)), 1));
    }

    @Test
    void localNotSentProofSurvivesAccountHaltWithoutInventedExchangeAuthority() {
        var tracker = new OrderLifecycleTracker();
        tracker.on(new OrderCommand.New("NEVER-SENT", "TEST", OwnOrder.Side.BUY, 10, BigDecimal.valueOf(100)));
        tracker.on(new ExecutionJournal.LocalNotSent("NEVER-SENT"));
        tracker.on(new ExecutionJournal.Halt("kill reconciliation"));
        assertFalse(tracker.order("NEVER-SENT").reconciliationRequired());
        tracker.on(new ExecutionJournal.Resume());
        assertEquals(tracker.view().orders(), ExecutionJournal.replay(tracker.journal()).view().orders());
    }

    @Test
    void unknownNewWithoutLocalNotSentProofStillNeedsAuthorityAfterHalt() {
        var tracker = new OrderLifecycleTracker();
        tracker.on(new OrderCommand.New("UNCERTAIN", "TEST", OwnOrder.Side.BUY, 10, BigDecimal.valueOf(100)));
        tracker.on(new ExecutionJournal.Halt("uncertain send"));
        assertTrue(tracker.order("UNCERTAIN").reconciliationRequired());
        assertThrows(IllegalArgumentException.class, () -> tracker.on(new ExecutionJournal.Resume()));
    }

    @Test
    void proofOfLocalNotSentAlsoResolvesDisconnectThatPrecededTheLocalProof() {
        var tracker = new OrderLifecycleTracker();
        tracker.on(new OrderCommand.New("QUEUED", "TEST", OwnOrder.Side.BUY, 10, BigDecimal.valueOf(100)));
        tracker.on(new ExecutionJournal.Connection(false));
        tracker.on(new ExecutionJournal.LocalNotSent("QUEUED"));
        tracker.on(new ExecutionJournal.Connection(true));
        tracker.on(new ExecutionJournal.Halt("reconciliation"));
        assertFalse(tracker.order("QUEUED").reconciliationRequired());
        tracker.on(new ExecutionJournal.Resume());
    }

    @Test
    void canonicalMapsIgnoreInsertionOrderAndSnapshotsAreSensitiveToActualValues() {
        assertEquals(CanonicalSnapshotSerializer.serialize(Map.of("a", 1L, "b", 2L)), CanonicalSnapshotSerializer.serialize(new TreeMap<>(Map.of("b", 2L, "a", 1L))));
        assertNotEquals(CanonicalSnapshotSerializer.sha256("a"), CanonicalSnapshotSerializer.sha256("b"));
    }

    @TestFactory
    Collection<DynamicTest> replayMatrixHasTenThousandExogenousStepsAndTwoCleanRuns() {
        var tests = new ArrayList<DynamicTest>();
        for (boolean faults : new boolean[]{false, true})
            for (var policy : SimulationConfiguration.Policy.values())
                tests.add(DynamicTest.dynamicTest(policy + " faults=" + faults, () -> {
                    var c = SimulationConfiguration.replay(policy, faults);
                    var a = new TradingSimulation(c).runReplay();
                    var b = new TradingSimulation(c).runReplay();
                    assertEquals(a, b);
                    assertEquals(a.canonical(), b.canonical());
                    assertEquals(a.checksum(), b.checksum());
                    assertEquals(10_000, a.counters().get("sourceSteps"));
                    assertTrue(a.reference().fillCount() > 0);
                    assertTrue(a.gateway().tradingReady());
                    if (faults) {
                        assertTrue(a.counters().get("reconciliationFailed") > 0);
                        assertEquals(1, a.counters().get("sessionRollovers"));
                        assertTrue(a.counters().get("marketRecoveryRequests") > 0);
                    }
                }));
        return tests;
    }
}
