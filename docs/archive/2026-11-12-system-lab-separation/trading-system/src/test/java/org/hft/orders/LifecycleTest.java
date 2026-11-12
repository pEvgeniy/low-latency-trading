package org.hft.orders;

import org.hft.examples.fix.MockExchange;
import org.hft.examples.fix.FixLifecycleExample;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;

import static org.hft.orders.OwnOrder.*;
import static org.junit.jupiter.api.Assertions.*;

class LifecycleTest {
    private static final BigDecimal PRICE = new BigDecimal("250.50");

    private static final class Scenario {
        final FixLifecycleExample strategy = new FixLifecycleExample();
        final MockExchange exchange = new MockExchange();
        void send(OrderCommand command) { exchange.receive(strategy.submit(command)); }
        void receive(String body) { strategy.receive(body); }
        void start() {
            send(new OrderCommand.New("N1", "TEST", Side.BUY, 100, PRICE));
            receive(exchange.acknowledgeNew("N1"));
        }
        OwnOrder order() { return strategy.tracker().order("N1"); }
        void assertReplay() {
            var original = strategy.tracker();
            assertEquals(original.view(), ExecutionJournal.replay(original.journal()).view());
            assertEquals(original.journal(), ExecutionJournal.replay(original.journal()).journal());
        }
    }

    @Test void requiredCancelFillRaceEndsCanceledWith60ExecutedAnd40Canceled() {
        var s = new Scenario(); s.start();
        s.receive(s.exchange.fill("N1", 40, PRICE));
        s.send(new OrderCommand.Cancel("C1", "N1"));
        assertEquals(Status.PARTIALLY_FILLED, s.order().status());
        assertEquals(60, s.order().leavesQty());
        assertFalse(s.order().pending().orElseThrow().acknowledged());
        s.receive(s.exchange.acknowledgePending("N1"));
        String trade20 = s.exchange.fill("N1", 20, PRICE);
        assertTrue(trade20.contains("150=F|39=6|"));
        s.receive(trade20);
        s.receive(s.exchange.complete("N1"));
        var beforeDuplicate = s.strategy.tracker().view();
        assertFalse(s.strategy.receive(trade20 + "43=Y|"));
        assertEquals(beforeDuplicate, s.strategy.tracker().view());
        assertEquals(Status.CANCELED, s.order().status());
        assertEquals(100, s.order().orderQty());
        assertEquals(60, s.order().cumQty());
        assertEquals(0, s.order().leavesQty());
        assertEquals(40, s.order().canceledRemainder());
        assertEquals(20, s.order().lastQty());
        assertEquals(PRICE.stripTrailingZeros(), s.order().lastPx());
        assertTrue(s.order().pending().isEmpty());
        s.assertReplay();
    }

    @Test void fillBeforePendingCancelAckUsesCurrentStatusAndMayCompleteWithoutPendingReport() {
        var s = new Scenario(); s.start();
        s.send(new OrderCommand.Cancel("C1", "N1"));
        String fill = s.exchange.fill("N1", 30, PRICE);
        assertTrue(fill.contains("150=F|39=1|"));
        s.receive(fill);
        s.receive(s.exchange.complete("N1"));
        assertEquals(30, s.order().cumQty());
        assertEquals(70, s.order().canceledRemainder());
        s.assertReplay();
    }

    @Test void completeFillWinsCancelRaceAndLateCancelRejectDoesNotLoseExecutions() {
        var s = new Scenario(); s.start();
        s.send(new OrderCommand.Cancel("C1", "N1"));
        s.receive(s.exchange.acknowledgePending("N1"));
        s.receive(s.exchange.fill("N1", 100, PRICE));
        assertEquals(Status.FILLED, s.order().status());
        assertEquals(OrderReport.OrdStatus.PENDING_CANCEL, OrderLifecycleTracker.wireStatus(s.order()));
        String reject = s.exchange.complete("N1");
        assertTrue(reject.startsWith("35=9|"));
        s.receive(reject);
        assertEquals(Status.FILLED, s.order().status());
        assertEquals(100, s.order().cumQty());
        assertEquals(0, s.order().canceledRemainder());
        assertTrue(s.order().pending().isEmpty());
        assertFalse(s.strategy.receive(reject)); // CancelReject has no fabricated ExecID.
        s.assertReplay();
    }

    @Test void replaceFillRaceRetainsOldTermsUntilAckAndKeepsChainCumQty() {
        var s = new Scenario(); s.start();
        s.receive(s.exchange.fill("N1", 40, PRICE));
        s.send(new OrderCommand.Replace("R1", "N1", 150, new BigDecimal("251.00")));
        s.receive(s.exchange.fill("N1", 10, PRICE)); // Before pending acknowledgement.
        s.receive(s.exchange.acknowledgePending("N1"));
        String racedTrade = s.exchange.fill("N1", 10, PRICE);
        assertTrue(racedTrade.contains("11=N1|"));
        assertTrue(racedTrade.contains("150=F|39=E|"));
        s.receive(racedTrade);
        assertEquals(100, s.order().orderQty());
        assertEquals(PRICE.stripTrailingZeros(), s.order().price());
        assertEquals(60, s.order().cumQty());
        String replaced = s.exchange.complete("N1");
        assertTrue(replaced.contains("150=5|39=1|")); // Replaced is ExecType, not a permanent working status.
        s.receive(replaced);
        assertEquals("R1", s.order().acceptedClOrdId());
        assertEquals(150, s.order().orderQty());
        assertEquals(90, s.order().leavesQty());
        s.receive(s.exchange.fill("N1", 20, new BigDecimal("250.75")));
        s.send(new OrderCommand.Cancel("C2", "N1"));
        assertEquals("R1", s.order().pending().orElseThrow().origClOrdId());
        s.receive(s.exchange.complete("N1"));
        assertEquals(80, s.order().cumQty());
        assertEquals(70, s.order().canceledRemainder());
        s.assertReplay();
    }

    @Test void fullFillWinsReplaceRaceAndReplaceRejectKeepsOldVersion() {
        var s = new Scenario(); s.start();
        s.send(new OrderCommand.Replace("R1", "N1", 150, new BigDecimal("251")));
        s.receive(s.exchange.acknowledgePending("N1"));
        s.receive(s.exchange.fill("N1", 100, PRICE));
        s.receive(s.exchange.complete("N1"));
        assertEquals(Status.FILLED, s.order().status());
        assertEquals("N1", s.order().acceptedClOrdId());
        assertEquals(100, s.order().orderQty());
        s.assertReplay();
    }

    @Test void replacementBelowRacedCumQtyStopsExecutingWithoutNegativeLeaves() {
        var s = new Scenario(); s.start();
        s.send(new OrderCommand.Replace("R1", "N1", 50, PRICE));
        s.receive(s.exchange.fill("N1", 60, PRICE));
        s.receive(s.exchange.complete("N1"));
        assertEquals(60, s.order().orderQty());
        assertEquals(60, s.order().cumQty());
        assertEquals(0, s.order().leavesQty());
        assertEquals(Status.FILLED, s.order().status());
        s.assertReplay();
    }

    @Test void rejectedModificationDoesNotRejectWorkingOrderOrAdvanceAcceptedId() {
        for (boolean replace : List.of(false, true)) {
            var s = new Scenario(); s.start();
            s.receive(s.exchange.fill("N1", 40, PRICE));
            s.send(replace ? new OrderCommand.Replace("M1", "N1", 150, PRICE) : new OrderCommand.Cancel("M1", "N1"));
            s.receive(s.exchange.acknowledgePending("N1"));
            s.receive(s.exchange.rejectModification("N1", 99));
            assertEquals(Status.PARTIALLY_FILLED, s.order().status());
            assertEquals("N1", s.order().acceptedClOrdId());
            assertEquals(100, s.order().orderQty());
            assertEquals(60, s.order().leavesQty());
            assertTrue(s.order().pending().isEmpty());
            s.send(new OrderCommand.Cancel("C2", "N1"));
            assertEquals("N1", s.order().pending().orElseThrow().origClOrdId());
            s.assertReplay();
        }
    }

    @Test void rejectedNewHasZeroLeavesAndRequestIdsAreNeverReused() {
        var s = new Scenario();
        var command = new OrderCommand.New("N1", "TEST", Side.SELL, 100, PRICE);
        s.send(command);
        s.receive(s.exchange.rejectNew("N1"));
        assertEquals(Status.REJECTED, s.order().status());
        assertEquals(0, s.order().cumQty());
        assertEquals(0, s.order().leavesQty());
        assertEquals(0, s.order().canceledRemainder());
        var before = s.strategy.tracker().view();
        assertThrows(IllegalArgumentException.class, () -> s.strategy.submit(command));
        assertThrows(IllegalArgumentException.class, () -> s.strategy.submit(new OrderCommand.Cancel("C1", "N1")));
        assertEquals(before, s.strategy.tracker().view());
        s.assertReplay();
    }

    @Test void commandsRequireKnownActionableOrderUniqueIdsAndSinglePendingAction() {
        var s = new Scenario(); s.start();
        var before = s.strategy.tracker().view();
        assertThrows(NoSuchElementException.class, () -> s.strategy.submit(new OrderCommand.Cancel("C1", "missing")));
        assertEquals(before, s.strategy.tracker().view());
        s.send(new OrderCommand.Cancel("C1", "N1"));
        var pending = s.strategy.tracker().view();
        assertThrows(IllegalArgumentException.class, () -> s.strategy.submit(new OrderCommand.Replace("R1", "N1", 150, PRICE)));
        assertEquals(pending, s.strategy.tracker().view());
        s.receive(s.exchange.rejectModification("N1", 99));
        var rejected = s.strategy.tracker().view();
        assertThrows(IllegalArgumentException.class, () -> s.strategy.submit(new OrderCommand.New("C1", "OTHER", Side.BUY, 1, PRICE)));
        assertEquals(rejected, s.strategy.tracker().view());
    }

    @Test void inconsistentReportsAreAtomicAndDoNotReserveTheirExecIds() {
        var s = new Scenario(); s.start();
        String good = s.exchange.fill("N1", 40, PRICE);
        var before = s.strategy.tracker().view();
        var journal = s.strategy.tracker().journal();
        for (String bad : List.of(good.replace("14=40|", "14=41|"),
                good.replace("151=60|", "151=59|"), good.replace("151=60|", "151=-1|"),
                good.replace("38=100|", "38=101|"), good.replace("39=1|", "39=2|"),
                good.replace("44=250.5|", "44=251|"), good.replace("37=X1|", "37=X9|"),
                good.replace("55=TEST|", "55=OTHER|"), good.replace("54=1|", "54=2|"),
                good.replace("32=40|", "32=101|"), good.replace("11=N1|", "11=missing|"),
                good.replace("150=F|", "150=5|"))) {
            assertThrows(RuntimeException.class, () -> s.receive(bad), bad);
            assertEquals(before, s.strategy.tracker().view());
            assertEquals(journal, s.strategy.tracker().journal());
        }
        s.receive(good);
        assertEquals(40, s.order().cumQty());
    }

    @Test void duplicateExecIdConflictsEvenAcrossDifferentOwnOrders() {
        var s = new Scenario(); s.start();
        String trade = s.exchange.fill("N1", 40, PRICE);
        s.receive(trade);
        var before = s.strategy.tracker().view();
        assertThrows(IllegalArgumentException.class, () -> s.receive(trade.replace("31=250.5|", "31=250.49|")));
        assertThrows(IllegalArgumentException.class, () -> s.receive(trade.replace("32=40|", "32=39|")));
        assertEquals(before, s.strategy.tracker().view());
        s.send(new OrderCommand.New("N2", "TEST", Side.SELL, 100, PRICE));
        String secondAck = s.exchange.acknowledgeNew("N2");
        var secondPending = s.strategy.tracker().view();
        assertThrows(IllegalArgumentException.class, () -> s.receive(secondAck.replace("17=E3|", "17=E2|")));
        assertEquals(secondPending, s.strategy.tracker().view());
        s.receive(secondAck);
    }

    @Test void incorrectRequestChainAndTerminalTransitionsCannotMutateOrder() {
        var s = new Scenario(); s.start();
        s.send(new OrderCommand.Cancel("C1", "N1"));
        String canceled = s.exchange.complete("N1");
        var before = s.strategy.tracker().view();
        assertThrows(IllegalArgumentException.class, () -> s.receive(canceled.replace("41=N1|", "41=C1|")));
        assertEquals(before, s.strategy.tracker().view());
        s.receive(canceled);
        var terminal = s.strategy.tracker().view();
        String lateTrade = "35=8|37=X1|11=N1|17=late|150=F|39=1|55=TEST|54=1|38=100|14=10|151=90|44=250.5|32=10|31=250.5|";
        assertThrows(IllegalArgumentException.class, () -> s.receive(lateTrade));
        assertEquals(terminal, s.strategy.tracker().view());
    }

    @Test void disconnectWithUnacknowledgedCancelNeverImpliesCanceled() {
        var s = new Scenario(); s.start();
        s.receive(s.exchange.fill("N1", 40, PRICE));
        s.send(new OrderCommand.Cancel("C1", "N1"));
        s.strategy.tracker().on(new ExecutionJournal.Connection(false));
        assertEquals(Status.PARTIALLY_FILLED, s.order().status());
        assertEquals(60, s.order().leavesQty());
        assertEquals(Action.CANCEL, s.order().pending().orElseThrow().action());
        assertTrue(s.order().reconciliationRequired());
        s.strategy.tracker().on(new ExecutionJournal.Connection(true));
        assertTrue(s.order().reconciliationRequired());
        assertThrows(IllegalArgumentException.class, () -> s.strategy.submit(new OrderCommand.New("N2", "TEST", Side.BUY, 100, PRICE)));
        assertThrows(IllegalArgumentException.class, () -> s.strategy.submit(new OrderCommand.Replace("R1", "N1", 200, PRICE)));
        s.assertReplay();
        // Only an explicitly trusted, ordered snapshot may resolve the missed cancellation/fill.
        s.strategy.tracker().on(new ExecutionJournal.Reconciliation("N1", "N1", "X1", Status.CANCELED, 100, 60, 0, PRICE));
        assertEquals(60, s.order().cumQty());
        assertEquals(40, s.order().canceledRemainder());
        assertFalse(s.order().reconciliationRequired());
        s.strategy.submit(new OrderCommand.New("N2", "TEST", Side.BUY, 1, PRICE));
        s.assertReplay();
    }

    @Test void authoritativeWorkingStateCanResolveUncertainCancelWithoutInventingCancellation() {
        var s = new Scenario(); s.start();
        s.send(new OrderCommand.Cancel("C1", "N1"));
        s.strategy.tracker().on(new ExecutionJournal.Connection(false));
        s.strategy.tracker().on(new ExecutionJournal.Connection(true));
        s.strategy.tracker().on(new ExecutionJournal.Reconciliation("N1", "N1", "X1", Status.NEW, 100, 0, 100, PRICE));
        assertEquals(Status.NEW, s.order().status());
        assertEquals(100, s.order().leavesQty());
        assertTrue(s.order().pending().isEmpty());
        assertFalse(s.order().reconciliationRequired());
        s.assertReplay();
    }

    @Test void unknownOrderCancelRejectRequiresReconciliationAndDoesNotRejectTheOrder() {
        var s = new Scenario(); s.start();
        s.send(new OrderCommand.Cancel("C1", "N1"));
        s.receive("35=9|37=NONE|11=C1|41=N1|39=8|434=1|102=1|");
        assertEquals(Status.NEW, s.order().status());
        assertEquals(100, s.order().leavesQty());
        assertTrue(s.order().reconciliationRequired());
        assertTrue(s.order().pending().isPresent());
        assertThrows(IllegalArgumentException.class, () -> s.strategy.submit(new OrderCommand.New("N2", "TEST", Side.BUY, 1, PRICE)));
        s.assertReplay();
    }

    @Test void authorityMustMatchKnownVersionAndNeverLoseKnownExecutions() {
        var s = new Scenario(); s.start();
        s.receive(s.exchange.fill("N1", 40, PRICE));
        s.send(new OrderCommand.Replace("R1", "N1", 150, new BigDecimal("251")));
        s.strategy.tracker().on(new ExecutionJournal.Connection(false));
        s.strategy.tracker().on(new ExecutionJournal.Connection(true));
        var before = s.strategy.tracker().view();
        for (var bad : List.of(
                new ExecutionJournal.Reconciliation("N1", "N1", "X1", Status.PARTIALLY_FILLED, 100, 39, 61, PRICE),
                new ExecutionJournal.Reconciliation("N1", "missing", "X1", Status.PARTIALLY_FILLED, 100, 40, 60, PRICE),
                new ExecutionJournal.Reconciliation("N1", "N1", "X2", Status.PARTIALLY_FILLED, 100, 40, 60, PRICE))) {
            assertThrows(IllegalArgumentException.class, () -> s.strategy.tracker().on(bad));
            assertEquals(before, s.strategy.tracker().view());
        }
        s.strategy.tracker().on(new ExecutionJournal.Reconciliation("N1", "R1", "X1", Status.PARTIALLY_FILLED,
                150, 60, 90, new BigDecimal("251")));
        assertEquals("R1", s.order().acceptedClOrdId());
        assertEquals(60, s.order().cumQty());
        assertFalse(s.order().reconciliationRequired());
        s.assertReplay();
    }

    @Test void deterministicJournalReplaySuppressesRepeatedReportsWithoutSuppressingConflicts() {
        var s = new Scenario(); s.start();
        s.receive(s.exchange.fill("N1", 40, PRICE));
        s.send(new OrderCommand.Cancel("C1", "N1"));
        s.receive(s.exchange.complete("N1"));
        var expanded = new ArrayList<ExecutionJournal.Entry>();
        for (var entry : s.strategy.tracker().journal()) {
            expanded.add(entry);
            if (entry instanceof OrderReport) expanded.add(entry);
        }
        // Even a late historical trade after terminal state is idempotent by ExecID.
        expanded.add(s.strategy.tracker().journal().stream().filter(e -> e instanceof OrderReport.ExecutionReport r
                && r.execType() == OrderReport.ExecType.TRADE).findFirst().orElseThrow());
        var replay = ExecutionJournal.replay(expanded);
        assertEquals(s.strategy.tracker().view(), replay.view());
        assertEquals(s.strategy.tracker().journal(), replay.journal());
        assertThrows(UnsupportedOperationException.class, () -> replay.journal().clear());
    }

    @Test void resolvingOneOrderDoesNotUnblockRiskWhileAnotherOrderRemainsUnknown() {
        var s = new Scenario(); s.start();
        s.send(new OrderCommand.New("N2", "TEST", Side.SELL, 50, PRICE));
        s.receive(s.exchange.acknowledgeNew("N2"));
        s.strategy.tracker().on(new ExecutionJournal.Connection(false));
        s.strategy.tracker().on(new ExecutionJournal.Connection(true));
        s.strategy.tracker().on(new ExecutionJournal.Reconciliation("N1", "N1", "X1", Status.NEW, 100, 0, 100, PRICE));
        assertThrows(IllegalArgumentException.class, () -> s.strategy.submit(new OrderCommand.New("N3", "TEST", Side.BUY, 1, PRICE)));
        s.strategy.tracker().on(new ExecutionJournal.Reconciliation("N2", "N2", "X2", Status.NEW, 50, 0, 50, PRICE));
        s.strategy.submit(new OrderCommand.New("N3", "TEST", Side.BUY, 1, PRICE));
        s.assertReplay();
    }

    @Test void fillsArrivingDuringReconciliationDoNotSilentlyClearUncertainty() {
        var s = new Scenario(); s.start();
        s.send(new OrderCommand.Cancel("C1", "N1"));
        s.strategy.tracker().on(new ExecutionJournal.Connection(false));
        s.strategy.tracker().on(new ExecutionJournal.Connection(true));
        s.receive(s.exchange.fill("N1", 20, PRICE));
        assertEquals(20, s.order().cumQty());
        assertTrue(s.order().reconciliationRequired());
        assertEquals(Action.CANCEL, s.order().pending().orElseThrow().action());
        s.assertReplay();
    }

    @Test void knownFullFillCannotBeResurrectedByInconsistentAuthority() {
        var s = new Scenario(); s.start();
        s.send(new OrderCommand.Replace("R1", "N1", 150, PRICE));
        s.receive(s.exchange.fill("N1", 100, PRICE));
        s.strategy.tracker().on(new ExecutionJournal.Connection(false));
        s.strategy.tracker().on(new ExecutionJournal.Connection(true));
        var before = s.strategy.tracker().view();
        assertThrows(IllegalArgumentException.class, () -> s.strategy.tracker().on(new ExecutionJournal.Reconciliation(
                "N1", "R1", "X1", Status.PARTIALLY_FILLED, 150, 100, 50, PRICE)));
        assertEquals(before, s.strategy.tracker().view());
        s.strategy.tracker().on(new ExecutionJournal.Reconciliation("N1", "N1", "X1", Status.FILLED, 100, 100, 0, PRICE));
        assertTrue(s.order().pending().isEmpty());
        assertFalse(s.order().reconciliationRequired());
        s.assertReplay();
    }

    @Test void reportMustReferenceTheAcceptedVersionAndCorrectPendingAction() {
        var s = new Scenario(); s.start();
        s.send(new OrderCommand.Replace("R1", "N1", 150, PRICE));
        String pending = s.exchange.acknowledgePending("N1");
        var before = s.strategy.tracker().view();
        assertThrows(IllegalArgumentException.class, () -> s.receive(pending.replace("150=E|39=E|", "150=6|39=6|")));
        assertEquals(before, s.strategy.tracker().view());
        s.receive(pending);
        s.receive(s.exchange.complete("N1"));
        String trade = s.exchange.fill("N1", 10, PRICE);
        var replaced = s.strategy.tracker().view();
        assertThrows(IllegalArgumentException.class, () -> s.receive(trade.replace("11=R1|", "11=N1|")));
        assertEquals(replaced, s.strategy.tracker().view());
        s.receive(trade);
        assertEquals(10, s.order().cumQty());
        s.assertReplay();
    }
}
