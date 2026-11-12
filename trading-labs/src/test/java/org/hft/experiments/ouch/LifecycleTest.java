package org.hft.experiments.ouch;

import org.hft.experiments.fix.ExecutionJournal;
import org.hft.experiments.fix.OrderCommand;
import org.hft.experiments.fix.OwnOrder;
import org.hft.experiments.fix.OrderUpdate;
import org.hft.experiments.fix.StrategySimulator;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.hft.experiments.ouch.Golden.*;
import static org.junit.jupiter.api.Assertions.*;

class LifecycleTest {
    private static final BigDecimal PRICE = new BigDecimal("250.50");
    private static OrderCommand.New newOrder(String id) { return new OrderCommand.New(id, "TEST", OwnOrder.Side.BUY, 100, PRICE); }
    private static OuchOrderAdapter live() {
        var adapter = new OuchOrderAdapter(); adapter.enter(101, newOrder("N1")); adapter.receive(1, bytes(A)); return adapter;
    }
    private static OwnOrder order(OuchOrderAdapter adapter) { return adapter.tracker().order("N1"); }
    private static void replayMatches(OuchOrderAdapter adapter) {
        var original = adapter.tracker();
        var expanded = new ArrayList<ExecutionJournal.Entry>();
        for (var entry : original.journal()) {
            expanded.add(entry);
            if (entry instanceof OrderUpdate) expanded.add(entry);
        }
        var replay = ExecutionJournal.replay(expanded);
        assertEquals(original.view(), replay.view()); assertEquals(original.journal(), replay.journal());
    }
    private static void assertHalted(OuchOrderAdapter adapter) {
        assertTrue(adapter.tracker().view().halted());
        assertTrue(order(adapter).reconciliationRequired());
        assertThrows(IllegalArgumentException.class, () -> adapter.enter(103, newOrder("N3")));
        assertThrows(IllegalArgumentException.class, () -> adapter.receive(adapter.nextDeliverySequence(), bytes(E20)));
    }

    @Test void requiredScenarioMatchesCompleteFixOwnOrderSnapshotAndJournalReplay() {
        var adapter = new OuchOrderAdapter();
        assertEquals(bytes(O), adapter.enter(101, newOrder("N1")));
        assertEquals(OwnOrder.Status.PENDING_NEW, order(adapter).status());
        adapter.receive(1, bytes(A));
        assertEquals(OwnOrder.Status.NEW, order(adapter).status()); assertEquals(100, order(adapter).leavesQty());
        adapter.receive(2, bytes(E40));
        assertEquals(40, order(adapter).cumQty()); assertEquals(60, order(adapter).leavesQty());
        assertEquals(bytes(X), adapter.cancel(101, "C1", 0));
        assertEquals(OwnOrder.Action.CANCEL, order(adapter).pending().orElseThrow().action());
        adapter.receive(3, bytes(E20));
        assertEquals(60, order(adapter).cumQty()); assertEquals(40, order(adapter).leavesQty());
        adapter.receive(4, bytes(C40));
        var before = adapter.tracker().view();
        assertFalse(adapter.receive(3, bytes(E20))); // Same delivery replay.
        assertFalse(adapter.receive(5, bytes(E20))); // Same match on a new synthetic delivery.
        assertFalse(adapter.receive(4, bytes(C40)));
        assertEquals(before, adapter.tracker().view());
        assertEquals(OwnOrder.Status.CANCELED, order(adapter).status());
        assertEquals(60, order(adapter).cumQty()); assertEquals(0, order(adapter).leavesQty());
        assertEquals(40, order(adapter).canceledRemainder());

        var fix = new StrategySimulator(); fix.submit(newOrder("N1"));
        fix.receive(fix("A", "0", "0", "N1", "", 100, 0, 100, 0));
        fix.receive(fix("501", "F", "1", "N1", "", 100, 40, 60, 40));
        fix.submit(new OrderCommand.Cancel("C1", "N1"));
        fix.receive(fix("P", "6", "6", "C1", "N1", 100, 40, 60, 0));
        fix.receive(fix("502", "F", "6", "N1", "", 100, 60, 40, 20));
        fix.receive(fix("C", "4", "4", "C1", "N1", 100, 60, 0, 0));
        assertEquals(fix.tracker().order("N1"), order(adapter));
        replayMatches(adapter);
    }

    @Test void replace120After40FilledUsesRemaining80AndCorrelatesBothReferences() {
        var adapter = live(); adapter.receive(2, bytes(E40));
        assertEquals(bytes(REQUEST_U), adapter.replace(101, 102, new OrderCommand.Replace("R1", "N1", 120, PRICE)));
        adapter.receive(3, bytes(U));
        var order = order(adapter);
        assertEquals("N1", order.rootId()); assertEquals("R1", order.acceptedClOrdId());
        assertEquals("1002", order.exchangeOrderId());
        assertEquals(120, order.orderQty()); assertEquals(40, order.cumQty()); assertEquals(80, order.leavesQty());
        var before = adapter.tracker().view();
        assertFalse(adapter.receive(3, bytes(U)));
        assertFalse(adapter.receive(2, bytes(E40))); // Duplicate old ref is suppressed before version validation.
        assertEquals(before, adapter.tracker().view());
        adapter.receive(4, integer(E20, 9, 102));
        assertEquals(60, order(adapter).cumQty()); assertEquals(60, order(adapter).leavesQty());
        var cancel = adapter.cancel(102, "C1", 0);
        assertEquals(102, cancel.getInt(1));
        replayMatches(adapter);
    }

    @Test void fillDuringReplaceWaitUsesOldReferenceAndPreservesAccumulatedExecutions() {
        var adapter = live(); adapter.receive(2, bytes(E40));
        adapter.replace(101, 102, new OrderCommand.Replace("R1", "N1", 120, PRICE));
        adapter.receive(3, bytes(E20));
        assertEquals(100, order(adapter).orderQty()); assertEquals(60, order(adapter).cumQty());
        assertEquals("N1", order(adapter).acceptedClOrdId());
        adapter.receive(4, integer(U, 18, 60).putLong(1, 4));
        assertEquals(120, order(adapter).orderQty()); assertEquals(60, order(adapter).cumQty());
        assertEquals(60, order(adapter).leavesQty());
        assertEquals("R1", order(adapter).acceptedClOrdId());
        replayMatches(adapter);
    }

    @Test void inconsistentRemainingQuantityCannotResetCumOrPublishReplacePartially() {
        var adapter = live(); adapter.receive(2, bytes(E40));
        adapter.replace(101, 102, new OrderCommand.Replace("R1", "N1", 120, PRICE));
        adapter.receive(3, bytes(E20));
        assertThrows(IllegalArgumentException.class, () -> adapter.receive(4, bytes(U))); // 80 instead of 60.
        assertEquals("N1", order(adapter).acceptedClOrdId()); assertEquals(60, order(adapter).cumQty());
        assertEquals(100, order(adapter).orderQty());
        assertHalted(adapter); replayMatches(adapter);
    }

    @Test void partialCLeavesOrderActiveAndIdenticalIndependentEventsAreNotDropped() {
        var adapter = live(); adapter.receive(2, bytes(E40));
        adapter.cancel(101, "C1", 80); // Intended total80, NOT cancel80 shares.
        var decrement20 = integer(C40, 13, 20);
        adapter.receive(3, decrement20);
        assertEquals(OwnOrder.Status.PARTIALLY_FILLED, order(adapter).status());
        assertEquals(80, order(adapter).orderQty()); assertEquals(40, order(adapter).cumQty()); assertEquals(40, order(adapter).leavesQty());
        assertTrue(order(adapter).pending().isEmpty());
        assertFalse(adapter.receive(3, decrement20));
        adapter.receive(4, decrement20); // Another real event may have exactly the same timestamp and bytes.
        assertEquals(60, order(adapter).orderQty()); assertEquals(20, order(adapter).leavesQty());
        adapter.receive(5, bytes(E20));
        assertEquals(OwnOrder.Status.FILLED, order(adapter).status()); assertEquals(60, order(adapter).cumQty());
        replayMatches(adapter);
    }

    @Test void unsolicitedCAndAcceptedDeadAreValidAutomaticCancels() {
        var adapter = live();
        adapter.receive(2, integer(C40, 13, 100));
        assertEquals(OwnOrder.Status.CANCELED, order(adapter).status()); assertEquals(100, order(adapter).canceledRemainder());
        replayMatches(adapter);
        var dead = new OuchOrderAdapter(); dead.enter(101, newOrder("N1"));
        dead.receive(1, character(A, 47, 'D'));
        assertEquals(OwnOrder.Status.CANCELED, order(dead).status()); assertEquals(0, order(dead).leavesQty());
        replayMatches(dead);
    }

    @Test void acceptedPriceImprovementIsPreservedWithoutChangingRequestedPrice() {
        var adapter = new OuchOrderAdapter(); adapter.enter(101, newOrder("N1"));
        adapter.receive(1, bytes(A).putLong(26, 2500000));
        assertEquals(new BigDecimal("250").stripTrailingZeros(), order(adapter).price());
        replayMatches(adapter);
        var bad = new OuchOrderAdapter(); bad.enter(101, newOrder("N1"));
        assertThrows(IllegalArgumentException.class, () -> bad.receive(1, bytes(A).putLong(26, 2510000)));
        assertEquals(OwnOrder.Status.PENDING_NEW, order(bad).status()); assertHalted(bad);
    }

    @Test void rejectionOfEnterAndReplaceHasDifferentMeaningAndConsumesNewReference() {
        var initial = new OuchOrderAdapter(); initial.enter(101, newOrder("N1")); initial.receive(1, bytes(J));
        assertEquals(OwnOrder.Status.REJECTED, order(initial).status()); assertEquals(0, order(initial).leavesQty());
        assertThrows(IllegalArgumentException.class, () -> initial.enter(101, newOrder("N2")));
        replayMatches(initial);
        var adapter = live(); adapter.receive(2, bytes(E40));
        adapter.replace(101, 102, new OrderCommand.Replace("R1", "N1", 120, PRICE));
        var rejection = integer(J, 9, 102).put(15, (byte) 'R');
        adapter.receive(3, rejection);
        assertEquals("N1", order(adapter).acceptedClOrdId()); assertEquals(60, order(adapter).leavesQty());
        assertTrue(order(adapter).pending().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> adapter.replace(101, 102, new OrderCommand.Replace("R2", "N1", 120, PRICE)));
        replayMatches(adapter);
    }

    @Test void crossCancelPendingAndCancelRejectAreNotGenericCancelAcks() {
        var full = new OuchOrderAdapter(); full.enter(101, newOrder("N1"), 'O'); full.receive(1, character(A, 46, 'O'));
        full.cancel(101, "C1", 0); full.receive(2, bytes(P));
        assertTrue(order(full).pending().orElseThrow().acknowledged());
        full.receive(3, bytes(E40)); full.receive(4, integer(C40, 13, 60));
        assertEquals(40, order(full).cumQty()); assertEquals(60, order(full).canceledRemainder());
        replayMatches(full);
        var partial = new OuchOrderAdapter(); partial.enter(101, newOrder("N1"), 'C'); partial.receive(1, character(A, 46, 'C'));
        partial.cancel(101, "C1", 80); partial.receive(2, bytes(I));
        assertEquals(100, order(partial).leavesQty()); assertEquals(OwnOrder.Status.NEW, order(partial).status());
        assertTrue(order(partial).pending().isEmpty()); replayMatches(partial);
    }

    @Test void userReferencesAreAccountWideStrictlyIncreasingAndLocalFailuresDoNotCreateExposure() {
        var adapter = live();
        var before = adapter.tracker().view();
        for (long invalid : List.of(101L, 100L, 0L, -1L, 0x1_0000_0000L)) {
            assertThrows(IllegalArgumentException.class, () -> adapter.enter(invalid, newOrder("N2")));
            assertEquals(before, adapter.tracker().view());
        }
        adapter.enter(200, newOrder("N2"));
        var second = adapter.tracker().view();
        assertThrows(IllegalArgumentException.class, () -> adapter.replace(101, 150, new OrderCommand.Replace("R1", "N1", 120, PRICE)));
        assertEquals(second, adapter.tracker().view());
        assertThrows(IllegalArgumentException.class, () -> adapter.enter(201, newOrder("N1"))); // Client ID also unique.
        assertEquals(second, adapter.tracker().view());
    }

    @Test void reconnectBeforeAcceptedKeepsUnknownStateAndOnlyExactResendIsPermitted() {
        var adapter = new OuchOrderAdapter(); var original = adapter.enter(101, newOrder("N1"));
        adapter.connection(false); adapter.connection(true);
        assertEquals(OwnOrder.Status.PENDING_NEW, order(adapter).status()); assertTrue(order(adapter).reconciliationRequired());
        var before = adapter.tracker().view();
        assertEquals(original, adapter.retransmit("N1"));
        assertEquals(before, adapter.tracker().view()); // No second New journal entry/exposure.
        assertThrows(IllegalArgumentException.class, () -> adapter.enter(101, newOrder("N1")));
        assertThrows(IllegalArgumentException.class, () -> adapter.enter(102, newOrder("N2")));
        adapter.receive(1, bytes(A));
        assertTrue(order(adapter).reconciliationRequired());
        adapter.tracker().on(authority(OwnOrder.Status.NEW, 100, 0, 100, false));
        adapter.enter(102, newOrder("N2"));
        replayMatches(adapter);
    }

    @Test void malformedMessageUnknownReferenceAndDeliveryGapFreezeProcessing() {
        for (int failure = 0; failure < 4; failure++) {
            var adapter = live();
            int selected = failure;
            assertThrows(IllegalArgumentException.class, () -> {
                switch (selected) {
                    case 0 -> adapter.receive(2, bytes(E40).limit(35));
                    case 1 -> adapter.receive(2, integer(E40, 9, 999));
                    case 2 -> adapter.receive(3, bytes(E40));
                    case 3 -> adapter.receive(2, bytes(E40).putShort(34, (short) 1));
                }
            });
            assertEquals(0, order(adapter).cumQty()); assertEquals(100, order(adapter).leavesQty());
            assertHalted(adapter); replayMatches(adapter);
        }
    }

    @Test void conflictingMatchOrDeliveryAndOverDecrementCannotChangeExposure() {
        for (int failure = 0; failure < 3; failure++) {
            var adapter = live(); adapter.receive(2, bytes(E40));
            int selected = failure;
            assertThrows(IllegalArgumentException.class, () -> {
                switch (selected) {
                    case 0 -> adapter.receive(3, integer(E40, 13, 20)); // Same match501, different quantity.
                    case 1 -> adapter.receive(2, bytes(E20)); // Same delivery, different match/payload.
                    case 2 -> adapter.receive(3, integer(C40, 13, 61));
                }
            });
            assertEquals(40, order(adapter).cumQty()); assertEquals(60, order(adapter).leavesQty());
            assertHalted(adapter); replayMatches(adapter);
        }
    }

    @Test void brokenTradeStopsEvenTerminalOrdersAndNeverAutomaticallyUndoesExecution() {
        var adapter = live(); adapter.receive(2, integer(E40, 13, 100));
        assertEquals(OwnOrder.Status.FILLED, order(adapter).status());
        assertThrows(IllegalArgumentException.class, () -> adapter.receive(3, bytes(B)));
        assertEquals(100, order(adapter).cumQty()); assertHalted(adapter);
        assertThrows(IllegalArgumentException.class, () -> adapter.resumeAfterReconciliation(4));
        assertThrows(IllegalArgumentException.class, () -> adapter.retransmit("N1"));
        // A trusted authority may explicitly correct executions; ordinary reconciliation cannot.
        assertThrows(IllegalArgumentException.class, () -> adapter.tracker().on(authority(OwnOrder.Status.PARTIALLY_FILLED, 100, 40, 60, false)));
        adapter.tracker().on(authority(OwnOrder.Status.PARTIALLY_FILLED, 100, 40, 60, true));
        assertTrue(adapter.tracker().view().halted()); // Reconciliation alone does not resume processing.
        adapter.resumeAfterReconciliation(4);
        assertFalse(adapter.tracker().view().halted()); assertEquals(40, order(adapter).cumQty());
        assertEquals(0, order(adapter).lastQty()); // No invented replacement trade details.
        assertFalse(adapter.receive(2, integer(E40, 13, 100))); // Do not re-add the original execution after correction.
        adapter.cancel(101, "C1", 0);
        replayMatches(adapter);
    }

    @Test void protocolHaltCanOnlyResumeAfterAuthorityAndExplicitStreamCutoff() {
        var adapter = live();
        assertThrows(IllegalArgumentException.class, () -> adapter.receive(2, integer(E40, 9, 999)));
        adapter.tracker().on(authority(OwnOrder.Status.NEW, 100, 0, 100, false));
        assertTrue(adapter.tracker().view().halted());
        assertThrows(IllegalArgumentException.class, () -> adapter.resumeAfterReconciliation(1));
        adapter.resumeAfterReconciliation(3);
        adapter.receive(3, bytes(E40));
        assertEquals(40, order(adapter).cumQty()); replayMatches(adapter);
    }

    @Test void sameMatchCanExecuteBothOwnSidesWithoutFalseDeduplication() {
        var adapter = live();
        adapter.enter(102, new OrderCommand.New("N2", "TEST", OwnOrder.Side.SELL, 100, PRICE));
        var secondAck = integer(A, 9, 102).put(13, (byte) 'S').putLong(36, 1002).put(49, (byte) '2');
        adapter.receive(2, secondAck);
        adapter.receive(3, bytes(E40));
        adapter.receive(4, integer(E40, 9, 102));
        assertEquals(40, order(adapter).cumQty()); assertEquals(40, adapter.tracker().order("N2").cumQty());
        replayMatches(adapter);
    }

    @Test void replacementHasSameEconomicStateAsFixDespiteDifferentExchangeReferenceIdentity() {
        var adapter = live(); adapter.receive(2, bytes(E40));
        adapter.replace(101, 102, new OrderCommand.Replace("R1", "N1", 120, PRICE)); adapter.receive(3, bytes(U));
        var fix = new StrategySimulator(); fix.submit(newOrder("N1"));
        fix.receive(fix("A", "0", "0", "N1", "", 100, 0, 100, 0));
        fix.receive(fix("501", "F", "1", "N1", "", 100, 40, 60, 40));
        fix.submit(new OrderCommand.Replace("R1", "N1", 120, PRICE));
        fix.receive(fix("R", "5", "1", "R1", "N1", 120, 40, 80, 0));
        var f = fix.tracker().order("N1"); var o = order(adapter);
        assertEquals(new OwnOrder(f.rootId(), f.acceptedClOrdId(), o.exchangeOrderId(), f.symbol(), f.side(), f.status(),
                f.orderQty(), f.cumQty(), f.leavesQty(), f.price(), f.lastQty(), f.lastPx(), f.pending(), f.reconciliationRequired()), o);
    }

    @Test void lostReplacementAckCanBeResolvedWithNewReferenceAndAuthoritativeRemaining() {
        var adapter = live(); adapter.receive(2, bytes(E40));
        adapter.replace(101, 102, new OrderCommand.Replace("R1", "N1", 120, PRICE));
        adapter.connection(false); adapter.connection(true);
        adapter.tracker().on(new ExecutionJournal.Reconciliation("N1", "R1", "1002", OwnOrder.Status.PARTIALLY_FILLED,
                120, 40, 80, PRICE));
        adapter.receive(3, integer(E20, 9, 102));
        assertEquals(60, order(adapter).cumQty()); assertEquals("1002", order(adapter).exchangeOrderId());
        replayMatches(adapter);
    }

    @Test void invalidLocalPriceAndSymbolDoNotReserveUserRefOrRegisterNewOrder() {
        var adapter = new OuchOrderAdapter();
        for (var command : List.of(new OrderCommand.New("N1", "TOOLONGSYMBOL", OwnOrder.Side.BUY, 100, PRICE),
                new OrderCommand.New("N1", "TEST", OwnOrder.Side.BUY, 100, new BigDecimal("250.50001")),
                new OrderCommand.New("N1", "TEST", OwnOrder.Side.BUY, 1000000, PRICE))) {
            assertThrows(RuntimeException.class, () -> adapter.enter(101, command));
            assertTrue(adapter.tracker().view().orders().isEmpty()); assertTrue(adapter.tracker().journal().isEmpty());
        }
        assertEquals(bytes(O), adapter.enter(101, newOrder("N1")));
    }

    @Test void incorrectCrossPendingAndNewVersionBeforeReplacementAckHaltWithoutCountingFills() {
        var continuous = live(); continuous.cancel(101, "C1", 0);
        assertThrows(IllegalArgumentException.class, () -> continuous.receive(2, bytes(P)));
        assertHalted(continuous);
        var adapter = live(); adapter.replace(101, 102, new OrderCommand.Replace("R1", "N1", 120, PRICE));
        assertThrows(IllegalArgumentException.class, () -> adapter.receive(2, integer(E40, 9, 102)));
        assertEquals(0, order(adapter).cumQty()); assertHalted(adapter);
    }

    private static ExecutionJournal.Reconciliation authority(OwnOrder.Status status, long qty, long cum, long leaves, boolean correction) {
        return new ExecutionJournal.Reconciliation("N1", "N1", "1001", status, qty, cum, leaves, PRICE, correction);
    }
    private static String fix(String execId, String exec, String status, String cl, String orig, long qty, long cum, long leaves, long last) {
        return "35=8|37=1001|11=" + cl + "|" + (orig.isEmpty() ? "" : "41=" + orig + "|")
                + "17=" + execId + "|150=" + exec + "|39=" + status + "|55=TEST|54=1|38=" + qty
                + "|14=" + cum + "|151=" + leaves + "|44=250.50|" + (last == 0 ? "" : "32=" + last + "|31=250.50|");
    }
}
