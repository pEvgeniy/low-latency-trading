package org.hft.experiments.risk;

import org.hft.experiments.fix.ExecutionJournal;
import org.hft.experiments.fix.FixMessage;
import org.hft.experiments.fix.OrderCommand;
import org.hft.experiments.fix.OrderUpdate;
import org.hft.experiments.fix.OwnOrder;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.hft.experiments.risk.RiskDecision.Reason.*;
import static org.hft.experiments.risk.RiskSnapshot.*;
import static org.junit.jupiter.api.Assertions.*;

class RiskTest {
    private static final long PRICE = 2_505_000; // $250.50, scale 10000.
    private static final PositionKey KEY = new PositionKey("A", "TEST");
    private static BigDecimal decimal(long units) { return BigDecimal.valueOf(units, 4); }
    private static RiskLimits.Budget budget(long qty, long orderNotional, long position, long outstanding) {
        return new RiskLimits.Budget(qty, orderNotional, position, outstanding);
    }
    private static RiskLimits.Budget generous() { return budget(10000, 10_000_000_000L, 10000, 10_000_000_000L); }
    private static OrderCommand.New buy(String id, long qty) { return new OrderCommand.New(id, "TEST", OwnOrder.Side.BUY, qty, decimal(PRICE)); }
    private static final class Lab {
        final AtomicLong clock = new AtomicLong(1000);
        final MockOrderGateway gateway = new MockOrderGateway();
        final PreTradeRiskManager risk;
        Lab(RiskLimits.Budget global) {
            this(new RiskLimits(global, Map.of("A", generous()), Map.of("TEST", generous()), 100, 1_000_000), Map.of());
        }
        Lab(RiskLimits limits, Map<PositionKey, Long> initial) {
            risk = new PreTradeRiskManager(limits, gateway, clock::get, initial);
            for (String symbol : limits.instruments().keySet()) risk.marketData(symbol, new PreTradeRiskManager.MarketData(PRICE, PRICE, 1000, true));
            risk.tradingReady(true);
        }
        RiskReservation reserve(OrderCommand.New command) {
            var decision = risk.reserveNew("A", command); assertTrue(decision.approved(), decision.toString());
            return decision.reservation().orElseThrow();
        }
        void send(OrderCommand.New command) { assertEquals(OrderGateway.Outcome.SENT, risk.submit(reserve(command))); }
        void start(long qty) { send(buy("N1", qty)); risk.onEvent(report("ACK", FixMessage.ExecType.NEW, FixMessage.OrdStatus.NEW, "N1", "", qty, 0, qty, 0, PRICE)); }
        Exposure exposure() { return risk.snapshot().positions().get(KEY); }
        void trade(String id, long total, long cum, long last) {
            risk.onEvent(report(id, FixMessage.ExecType.TRADE, cum == total ? FixMessage.OrdStatus.FILLED : FixMessage.OrdStatus.PARTIALLY_FILLED,
                    "N1", "", total, cum, total - cum, last, PRICE));
        }
        RiskReservation replace(long total, long price) {
            var decision = risk.reserveReplace(new OrderCommand.Replace("R1", "N1", total, decimal(price)));
            assertTrue(decision.approved(), decision.toString()); return decision.reservation().orElseThrow();
        }
        void assertAccounting(long position, long buy, long sell, long notional) {
            assertEquals(new Exposure(position, buy, sell, notional, Math.addExact(position, buy), Math.subtractExact(position, sell)), exposure());
        }
    }

    @Test void main100Then40Cancel20AckDuplicateEndsPosition60AndNoReservation() {
        var lab = new Lab(budget(1000, 500_000_000, 100, 300_000_000));
        lab.start(100); lab.assertAccounting(0, 100, 0, 100 * PRICE);
        var beforeSecond = lab.risk.snapshot();
        assertEquals(MAX_POSITION, lab.risk.reserveNew("A", buy("N2", 10)).reason());
        assertEquals(beforeSecond, lab.risk.snapshot()); assertEquals(List.of("N1"), lab.gateway.attempts());
        lab.trade("T40", 100, 40, 40); lab.assertAccounting(40, 60, 0, 60 * PRICE);
        var cancel = lab.risk.reserveCancel(new OrderCommand.Cancel("C1", "N1")).reservation().orElseThrow();
        lab.risk.submit(cancel); lab.assertAccounting(40, 60, 0, 60 * PRICE);
        var duplicate = report("T20", FixMessage.ExecType.TRADE, FixMessage.OrdStatus.PARTIALLY_FILLED, "N1", "", 100, 60, 40, 20, PRICE);
        lab.risk.onEvent(duplicate); lab.assertAccounting(60, 40, 0, 40 * PRICE);
        lab.risk.onEvent(report("CANCEL", FixMessage.ExecType.CANCELED, FixMessage.OrdStatus.CANCELED, "C1", "N1", 100, 60, 0, 0, PRICE));
        lab.assertAccounting(60, 0, 0, 0);
        var finalState = lab.risk.snapshot();
        assertFalse(lab.risk.onEvent(duplicate));
        assertFalse(lab.risk.onOrderStateChanged(lab.risk.order("N1")));
        assertEquals(finalState, lab.risk.snapshot());
        assertEquals(OwnOrder.Status.CANCELED, lab.risk.order("N1").status());
        assertEquals(40, lab.risk.order("N1").canceledRemainder());
        assertEquals(lab.risk.order("N1"), ExecutionJournal.replay(lab.risk.journal()).order("N1"));
    }

    @Test void pendingNewReservesBeforeGatewayAndNoGatewayCanBypassReservation() {
        var lab = new Lab(generous()); var token = lab.reserve(buy("N1", 100));
        lab.assertAccounting(0, 100, 0, 100 * PRICE); assertTrue(lab.gateway.attempts().isEmpty());
        assertEquals(OwnOrder.Status.PENDING_NEW, lab.risk.order("N1").status());
        assertThrows(IllegalStateException.class, () -> lab.gateway.submit(token));
        assertTrue(lab.gateway.attempts().isEmpty());
        assertEquals(OrderGateway.Outcome.SENT, lab.risk.submit(token));
        assertThrows(IllegalStateException.class, () -> lab.risk.submit(token));
        assertThrows(IllegalStateException.class, () -> lab.gateway.submit(token));
        assertEquals(List.of("N1"), lab.gateway.attempts());
        var other = new Lab(generous());
        assertThrows(IllegalArgumentException.class, () -> other.risk.submit(token));
        assertTrue(other.gateway.attempts().isEmpty());
    }

    @Test void gatewayObservesCommittedReservationAtTheActualSendBoundary() {
        var clock = new AtomicLong(1000);
        var holder = new java.util.concurrent.atomic.AtomicReference<PreTradeRiskManager>();
        var risk = new PreTradeRiskManager(new RiskLimits(generous(), Map.of("A", generous()), Map.of("TEST", generous()), 100, 0),
                reservation -> {
                    reservation.verifyDispatch();
                    assertEquals(100 * PRICE, holder.get().snapshot().global().outstandingNotional());
                    assertEquals(RiskReservation.State.SENDING, holder.get().snapshot().reservations().get("N1"));
                    return OrderGateway.Outcome.SENT;
                }, clock::get);
        holder.set(risk);
        risk.marketData("TEST", new PreTradeRiskManager.MarketData(PRICE, PRICE, 1000, true)); risk.tradingReady(true);
        var token = risk.reserveNew("A", buy("N1", 100)).reservation().orElseThrow();
        assertEquals(100 * PRICE, risk.snapshot().global().outstandingNotional());
        assertEquals(OrderGateway.Outcome.SENT, risk.submit(token));
    }

    @Test void exactBudgetBoundaryIsAcceptedAndOneMoreShareIsRejected() {
        for (var constraint : List.of(
                budget(100, Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE),
                budget(1000, 100 * PRICE, Long.MAX_VALUE, Long.MAX_VALUE),
                budget(1000, Long.MAX_VALUE, 100, Long.MAX_VALUE),
                budget(1000, Long.MAX_VALUE, Long.MAX_VALUE, 100 * PRICE))) {
            var lab = new Lab(constraint);
            assertTrue(lab.risk.reserveNew("A", buy("N1", 100)).approved());
            var rejected = new Lab(constraint).risk.reserveNew("A", buy("N1", 101));
            assertFalse(rejected.approved());
            assertTrue(List.of(MAX_ORDER_QTY, MAX_ORDER_NOTIONAL, MAX_POSITION, MAX_OUTSTANDING_NOTIONAL).contains(rejected.reason()));
        }
    }

    @Test void grossOutstandingNotionalSumsBuyAndSellWithoutOffset() {
        var lab = new Lab(budget(1000, Long.MAX_VALUE, 1000, 100 * PRICE));
        lab.reserve(buy("N1", 60));
        var sell = new OrderCommand.New("N2", "TEST", OwnOrder.Side.SELL, 60, decimal(PRICE));
        assertEquals(MAX_OUTSTANDING_NOTIONAL, lab.risk.reserveNew("A", sell).reason());
        lab.assertAccounting(0, 60, 0, 60 * PRICE);
    }

    @Test void worstLongAndWorstShortDoNotAssumeOppositeOrdersWillFillTogether() {
        var lab = new Lab(budget(1000, Long.MAX_VALUE, 100, Long.MAX_VALUE));
        lab.reserve(buy("N1", 100));
        assertTrue(lab.risk.reserveNew("A", new OrderCommand.New("S1", "TEST", OwnOrder.Side.SELL, 100, decimal(PRICE))).approved());
        lab.assertAccounting(0, 100, 100, 200 * PRICE);
        assertEquals(MAX_POSITION, lab.risk.reserveNew("A", buy("N2", 1)).reason());
        assertEquals(MAX_POSITION, lab.risk.reserveNew("A", new OrderCommand.New("S2", "TEST", OwnOrder.Side.SELL, 1, decimal(PRICE))).reason());
    }

    @Test void existingLongAndShortPositionsConstrainTheAppropriateBoundary() {
        for (long initial : List.of(40L, -40L)) {
            var limits = new RiskLimits(budget(1000, Long.MAX_VALUE, 100, Long.MAX_VALUE), Map.of("A", generous()), Map.of("TEST", generous()), 100, 0);
            var lab = new Lab(limits, Map.of(KEY, initial));
            var side = initial > 0 ? OwnOrder.Side.BUY : OwnOrder.Side.SELL;
            assertEquals(MAX_POSITION, lab.risk.reserveNew("A", new OrderCommand.New("N1", "TEST", side, 61, decimal(PRICE))).reason());
            assertTrue(lab.risk.reserveNew("A", new OrderCommand.New("N1", "TEST", side, 60, decimal(PRICE))).approved());
        }
    }

    @Test void replaceReservesMaxOldAndProposedAndRecalculatesDuringFillRace() {
        var lab = new Lab(generous()); lab.start(100); lab.trade("T40", 100, 40, 40);
        lab.risk.submit(lab.replace(120, PRICE));
        lab.assertAccounting(40, 80, 0, 80 * PRICE);
        lab.trade("T20", 100, 60, 20);
        lab.assertAccounting(60, 60, 0, 60 * PRICE);
        lab.risk.onEvent(report("REPLACED", FixMessage.ExecType.REPLACED, FixMessage.OrdStatus.PARTIALLY_FILLED, "R1", "N1", 120, 60, 60, 0, PRICE));
        lab.assertAccounting(60, 60, 0, 60 * PRICE);
        assertTrue(lab.risk.order("N1").pending().isEmpty());
    }

    @Test void replaceNotionalUsesMaxOfTwoOutcomesIncludingPriceChange() {
        var lab = new Lab(generous()); lab.start(100); lab.trade("T40", 100, 40, 40);
        long newPrice = 3_000_000;
        lab.risk.submit(lab.replace(80, newPrice));
        lab.assertAccounting(40, 60, 0, 60 * PRICE); // max(60*250.50,40*300), not maxQty*maxPrice.
        lab.trade("T20", 100, 60, 20);
        lab.assertAccounting(60, 40, 0, 40 * PRICE);
        lab.risk.onEvent(report("R", FixMessage.ExecType.REPLACED, FixMessage.OrdStatus.PARTIALLY_FILLED, "R1", "N1", 80, 60, 20, 0, newPrice));
        lab.assertAccounting(60, 20, 0, 20 * newPrice);
    }

    @Test void completeFillStillHoldsProposedReplaceRemainderUntilRequestIsResolved() {
        var lab = new Lab(generous()); lab.start(100);
        lab.risk.submit(lab.replace(120, PRICE));
        lab.trade("FULL", 100, 100, 100);
        lab.assertAccounting(100, 20, 0, 20 * PRICE);
        lab.risk.onEvent(new FixMessage.CancelReject("X1", "R1", "N1", FixMessage.OrdStatus.FILLED, OwnOrder.Action.REPLACE, 0));
        lab.assertAccounting(100, 0, 0, 0);
    }

    @Test void fillBeforeLocalReplaceDispatchPreventsSendingOnTerminalOrder() {
        var lab = new Lab(generous()); lab.start(100);
        var replacement = lab.replace(120, PRICE);
        lab.trade("FULL", 100, 100, 100); lab.assertAccounting(100, 20, 0, 20 * PRICE);
        assertEquals(OrderGateway.Outcome.DEFINITELY_NOT_SENT, lab.risk.submit(replacement));
        lab.assertAccounting(100, 0, 0, 0);
        assertEquals(List.of("N1"), lab.gateway.attempts());
    }

    @Test void rejectedNewAndRejectedReplaceReleaseOnlyTheirConfirmedLiability() {
        var lab = new Lab(generous()); lab.send(buy("N1", 100));
        lab.risk.onEvent(report("REJECT", FixMessage.ExecType.REJECTED, FixMessage.OrdStatus.REJECTED, "N1", "", 100, 0, 0, 0, PRICE));
        lab.assertAccounting(0, 0, 0, 0);
        var replace = new Lab(generous()); replace.start(100); replace.trade("T40", 100, 40, 40);
        replace.risk.submit(replace.replace(120, PRICE));
        replace.risk.onEvent(new FixMessage.CancelReject("X1", "R1", "N1", FixMessage.OrdStatus.PARTIALLY_FILLED, OwnOrder.Action.REPLACE, 99));
        replace.assertAccounting(40, 60, 0, 60 * PRICE);
    }

    @Test void certainLocalFailuresReleaseReservationAndKeepRequestIdsConsumed() {
        for (var mode : List.of(MockOrderGateway.Mode.NOT_SENT, MockOrderGateway.Mode.THROW_NOT_SENT)) {
            var lab = new Lab(generous()); lab.gateway.mode(mode);
            assertEquals(OrderGateway.Outcome.DEFINITELY_NOT_SENT, lab.risk.submit(lab.reserve(buy("N1", 100))));
            lab.assertAccounting(0, 0, 0, 0);
            assertEquals(OwnOrder.Status.REJECTED, lab.risk.order("N1").status());
            assertEquals(DUPLICATE_REQUEST, lab.risk.reserveNew("A", buy("N1", 100)).reason());
            assertFalse(lab.risk.snapshot().reconciliationRequired());
            assertEquals(lab.risk.order("N1"), ExecutionJournal.replay(lab.risk.journal()).order("N1"));
        }
    }

    @Test void certainLocalReplaceFailureRestoresOldReserveWithoutUndoingRacedFill() {
        var lab = new Lab(generous()); lab.start(100); lab.trade("T40", 100, 40, 40);
        var token = lab.replace(120, PRICE);
        lab.trade("T20", 100, 60, 20);
        lab.gateway.mode(MockOrderGateway.Mode.THROW_NOT_SENT);
        lab.risk.submit(token); lab.assertAccounting(60, 40, 0, 40 * PRICE);
        assertTrue(lab.risk.order("N1").pending().isEmpty());
        assertEquals("N1", lab.risk.order("N1").acceptedClOrdId());
    }

    @Test void ambiguousSendAndGenericExceptionKeepFullReservationUntilAuthority() {
        for (var mode : List.of(MockOrderGateway.Mode.UNKNOWN, MockOrderGateway.Mode.THROW_UNKNOWN)) {
            var lab = new Lab(generous()); lab.gateway.mode(mode);
            assertEquals(OrderGateway.Outcome.UNKNOWN, lab.risk.submit(lab.reserve(buy("N1", 100))));
            lab.assertAccounting(0, 100, 0, 100 * PRICE);
            assertTrue(lab.risk.snapshot().reconciliationRequired());
            assertEquals(RECONCILIATION_REQUIRED, lab.risk.reserveNew("A", buy("N2", 1)).reason());
            lab.risk.reconcile(List.of(authority(OwnOrder.Status.CANCELED, 100, 40, 0)));
            lab.assertAccounting(40, 0, 0, 0);
            assertFalse(lab.risk.snapshot().reconciliationRequired());
            assertEquals(lab.risk.order("N1"), ExecutionJournal.replay(lab.risk.journal()).order("N1"));
        }
    }

    @Test void ambiguousReplaceRetainsBothOutcomesAndAuthorityCanKeepOldVersion() {
        var lab = new Lab(generous()); lab.start(100); lab.trade("T40", 100, 40, 40);
        lab.gateway.mode(MockOrderGateway.Mode.UNKNOWN); lab.risk.submit(lab.replace(120, PRICE));
        lab.assertAccounting(40, 80, 0, 80 * PRICE);
        lab.risk.reconcile(List.of(authority(OwnOrder.Status.PARTIALLY_FILLED, 100, 40, 60)));
        lab.assertAccounting(40, 60, 0, 60 * PRICE);
    }

    @Test void tradingReadinessStalenessCollarInstrumentAndKillSwitchRejectBeforeReservation() {
        var lab = new Lab(generous());
        var empty = lab.risk.snapshot();
        assertEquals(UNKNOWN_ACCOUNT, lab.risk.reserveNew("missing", buy("N1", 1)).reason());
        assertEquals(UNKNOWN_INSTRUMENT, lab.risk.reserveNew("A", new OrderCommand.New("N1", "OTHER", OwnOrder.Side.BUY, 1, decimal(PRICE))).reason());
        assertEquals(empty, lab.risk.snapshot());
        lab.risk.tradingReady(false); assertEquals(NOT_TRADING_READY, lab.risk.reserveNew("A", buy("N1", 1)).reason());
        lab.risk.tradingReady(true); lab.clock.set(1101); assertEquals(STALE_MARKET_DATA, lab.risk.reserveNew("A", buy("N1", 1)).reason());
        lab.clock.set(999); assertEquals(STALE_MARKET_DATA, lab.risk.reserveNew("A", buy("N1", 1)).reason());
        lab.clock.set(1000);
        assertEquals(PRICE_OUTSIDE_COLLAR, lab.risk.reserveNew("A", new OrderCommand.New("N1", "TEST", OwnOrder.Side.BUY, 1, decimal(PRICE + 1_000_001))).reason());
        lab.risk.killSwitch(true); assertEquals(KILL_SWITCH, lab.risk.reserveNew("A", buy("N1", 1)).reason());
        assertTrue(lab.risk.journal().isEmpty()); assertTrue(lab.gateway.attempts().isEmpty());
    }

    @Test void sendRechecksSafetyAfterReservationAndReleasesOnlyUnsentCommand() {
        for (int change = 0; change < 3; change++) {
            var lab = new Lab(generous()); var token = lab.reserve(buy("N1", 100));
            switch (change) { case 0 -> lab.risk.killSwitch(true); case 1 -> lab.risk.tradingReady(false); case 2 -> lab.clock.set(1101); }
            assertEquals(OrderGateway.Outcome.DEFINITELY_NOT_SENT, lab.risk.submit(token));
            assertTrue(lab.gateway.attempts().isEmpty()); lab.assertAccounting(0, 0, 0, 0);
        }
    }

    @Test void killSwitchAndStaleDataDoNotPreventCancelOrRiskReducingReplace() {
        var lab = new Lab(generous()); lab.start(100); lab.risk.killSwitch(true); lab.clock.set(100000);
        var reduced = lab.replace(80, PRICE);
        assertEquals(OrderGateway.Outcome.SENT, lab.risk.submit(reduced));
        lab.risk.onEvent(report("R", FixMessage.ExecType.REPLACED, FixMessage.OrdStatus.NEW, "R1", "N1", 80, 0, 80, 0, PRICE));
        var cancel = lab.risk.reserveCancel(new OrderCommand.Cancel("C1", "N1"));
        assertTrue(cancel.approved()); assertEquals(OrderGateway.Outcome.SENT, lab.risk.submit(cancel.reservation().orElseThrow()));
        lab.assertAccounting(0, 80, 0, 80 * PRICE);
    }

    @Test void repeatNotificationsIncludingHistoricalStatesNeverChangeAccounting() {
        var lab = new Lab(generous()); lab.start(100); var old = lab.risk.order("N1");
        lab.trade("T40", 100, 40, 40); var current = lab.risk.snapshot();
        assertFalse(lab.risk.onOrderStateChanged(old)); assertFalse(lab.risk.onOrderStateChanged(lab.risk.order("N1")));
        assertEquals(current, lab.risk.snapshot());
    }

    @Test void mismatchHoldsLastValidRiskAndBlocksCommandsUntilReconciliation() {
        var lab = new Lab(generous()); lab.start(100); lab.trade("T40", 100, 40, 40);
        var good = lab.risk.order("N1");
        var inconsistent = new OwnOrder(good.rootId(), good.acceptedClOrdId(), good.exchangeOrderId(), good.symbol(), good.side(),
                OwnOrder.Status.CANCELED, 100, 40, 0, good.price(), 40, good.lastPx(), java.util.Optional.empty(), false);
        lab.risk.onOrderStateChanged(inconsistent);
        lab.assertAccounting(40, 60, 0, 60 * PRICE);
        assertEquals(RECONCILIATION_REQUIRED, lab.risk.reserveNew("A", buy("N2", 1)).reason());
        lab.risk.reconcile(List.of(authority(OwnOrder.Status.CANCELED, 100, 40, 0)));
        lab.assertAccounting(40, 0, 0, 0); assertFalse(lab.risk.snapshot().reconciliationRequired());
    }

    @Test void conflictingOrInvalidReportsDoNotPublishPartialPositionOrFreeReserve() {
        var lab = new Lab(generous()); lab.start(100); lab.trade("T40", 100, 40, 40);
        var conflict = report("T40", FixMessage.ExecType.TRADE, FixMessage.OrdStatus.PARTIALLY_FILLED, "N1", "", 100, 60, 40, 20, PRICE);
        assertThrows(IllegalArgumentException.class, () -> lab.risk.onEvent(conflict));
        lab.assertAccounting(40, 60, 0, 60 * PRICE);
        assertTrue(lab.risk.snapshot().reconciliationRequired());
    }

    @Test void authoritativeReconciliationIsAtomicAcrossOrdersAndNeverReleasesOnPartialFailure() {
        var lab = new Lab(generous()); lab.send(buy("N1", 40)); lab.send(buy("N2", 60));
        lab.risk.onEvent(new ExecutionJournal.Halt("test authority")); var before = lab.risk.snapshot();
        assertThrows(IllegalArgumentException.class, () -> lab.risk.reconcile(List.of(authority(OwnOrder.Status.CANCELED, 40, 0, 0))));
        assertEquals(before, lab.risk.snapshot()); // N2 still unresolved, so N1 was not partially released.
        assertThrows(IllegalArgumentException.class, () -> lab.risk.reconcile(List.of(
                authority(OwnOrder.Status.CANCELED, 40, 0, 0),
                new ExecutionJournal.Reconciliation("N2", "N2", "X2", OwnOrder.Status.CANCELED, 61, 0, 0, decimal(PRICE)))));
        assertEquals(before, lab.risk.snapshot());
        lab.risk.reconcile(List.of(authority(OwnOrder.Status.CANCELED, 40, 0, 0),
                new ExecutionJournal.Reconciliation("N2", "N2", "X2", OwnOrder.Status.CANCELED, 60, 0, 0, decimal(PRICE))));
        lab.assertAccounting(0, 0, 0, 0);
    }

    @Test void concurrentReserveNewCannotOversubscribeSharedBudget() throws Exception {
        var lab = new Lab(budget(1000, Long.MAX_VALUE, 100, Long.MAX_VALUE));
        var ready = new CountDownLatch(2); var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> { ready.countDown(); assertTrue(start.await(5, TimeUnit.SECONDS)); return lab.risk.reserveNew("A", buy("N1", 60)); });
            var second = pool.submit(() -> { ready.countDown(); assertTrue(start.await(5, TimeUnit.SECONDS)); return lab.risk.reserveNew("A", buy("N2", 60)); });
            assertTrue(ready.await(5, TimeUnit.SECONDS)); start.countDown();
            var a = first.get(5, TimeUnit.SECONDS); var b = second.get(5, TimeUnit.SECONDS);
            assertEquals(1, (a.approved() ? 1 : 0) + (b.approved() ? 1 : 0));
            assertEquals(MAX_POSITION, a.approved() ? b.reason() : a.reason());
            lab.assertAccounting(0, 60, 0, 60 * PRICE);
            var winner = a.approved() ? a : b;
            lab.risk.submit(winner.reservation().orElseThrow());
            assertEquals(1, lab.gateway.attempts().size());
        } finally { start.countDown(); }
    }

    @Test void rejectedReplaceDoesNotConsumeBudgetOrCreatePendingAction() {
        var lab = new Lab(budget(1000, Long.MAX_VALUE, 100, Long.MAX_VALUE));
        lab.start(100); lab.trade("T40", 100, 40, 40);
        var before = lab.risk.snapshot();
        var decision = lab.risk.reserveReplace(new OrderCommand.Replace("R1", "N1", 120, decimal(PRICE)));
        assertEquals(MAX_POSITION, decision.reason());
        assertEquals(before, lab.risk.snapshot()); assertTrue(lab.risk.order("N1").pending().isEmpty());
    }

    @Test void reconnectAndDuplicateReserveCannotReleaseUncertainOrder() {
        var lab = new Lab(generous()); lab.start(100);
        lab.risk.onEvent(new ExecutionJournal.Connection(false));
        lab.risk.onEvent(new ExecutionJournal.Connection(true));
        lab.assertAccounting(0, 100, 0, 100 * PRICE);
        assertEquals(RECONCILIATION_REQUIRED, lab.risk.reserveNew("A", buy("N2", 1)).reason());
        assertEquals(DUPLICATE_REQUEST, lab.risk.reserveNew("A", buy("N1", 100)).reason());
        lab.risk.reconcile(List.of(authority(OwnOrder.Status.NEW, 100, 0, 100)));
        assertFalse(lab.risk.snapshot().reconciliationRequired());
        assertFalse(lab.risk.reserveNew("A", buy("N1", 100)).approved());
        assertEquals(List.of("N1"), lab.gateway.attempts());
    }

    @Test void reportForUnsentReservationCannotMakeThatCommandSendableAgain() {
        var lab = new Lab(generous()); var token = lab.reserve(buy("N1", 100));
        assertThrows(IllegalArgumentException.class, () -> lab.risk.onEvent(report("ACK", FixMessage.ExecType.NEW,
                FixMessage.OrdStatus.NEW, "N1", "", 100, 0, 100, 0, PRICE)));
        assertTrue(lab.risk.snapshot().reconciliationRequired());
        assertEquals(OwnOrder.Status.PENDING_NEW, lab.risk.order("N1").status());
        assertEquals(OrderGateway.Outcome.DEFINITELY_NOT_SENT, lab.risk.submit(token));
        assertTrue(lab.gateway.attempts().isEmpty());
    }

    private static FixMessage.ExecutionReport report(String id, FixMessage.ExecType type, FixMessage.OrdStatus status,
                                                     String cl, String orig, long qty, long cum, long leaves, long last, long price) {
        return new FixMessage.ExecutionReport(id, "X1", cl, orig, "TEST", OwnOrder.Side.BUY, type, status,
                qty, cum, leaves, decimal(price), last, last == 0 ? BigDecimal.ZERO : decimal(PRICE));
    }
    private static ExecutionJournal.Reconciliation authority(OwnOrder.Status status, long qty, long cum, long leaves) {
        return new ExecutionJournal.Reconciliation("N1", "N1", "X1", status, qty, cum, leaves, decimal(PRICE));
    }
}
