package org.hft.simulation;

import org.hft.orders.*;
import org.hft.risk.*;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TrackerJournalCopyTest {
    private OrderCommand.New order(String id, OwnOrder.Side side) {
        return new OrderCommand.New(id, "TEST", side, 1, BigDecimal.valueOf(10000));
    }

    private PreTradeRiskManager risk() {
        var budget = new RiskLimits.Budget(10, Long.MAX_VALUE, 1, Long.MAX_VALUE);
        var risk = new PreTradeRiskManager(new RiskLimits(budget, Map.of("A", budget), Map.of("TEST", budget),
                Long.MAX_VALUE, 10_000_000), token -> {
                    token.verifyDispatch(); return OrderGateway.Outcome.SENT;
                }, () -> 0);
        risk.tradingReady(true);
        risk.marketData("TEST", new PreTradeRiskManager.MarketData(99_900_000, 100_100_000, 0, true));
        return risk;
    }

    @Test void branchesAndNestedCopiesKeepIndependentChronologicalJournalsAndSnapshots() {
        var root = new OrderLifecycleTracker();
        var first = order("first", OwnOrder.Side.BUY);
        var second = order("second", OwnOrder.Side.BUY);
        var third = order("third", OwnOrder.Side.SELL);
        var fourth = order("fourth", OwnOrder.Side.SELL);
        root.on(first);
        var oldSnapshot = root.journal();
        var branch = root.copy();
        branch.on(second);
        root.on(third);
        var nested = branch.copy();
        nested.on(fourth);
        assertEquals(List.of(first), oldSnapshot);
        assertEquals(List.of(first, third), root.journal());
        assertEquals(List.of(first, second), branch.journal());
        assertEquals(List.of(first, second, fourth), nested.journal());
        assertThrows(UnsupportedOperationException.class, () -> oldSnapshot.add(second));
        for (var tracker : List.of(root, branch, nested)) {
            assertEquals(tracker.view(), ExecutionJournal.replay(tracker.journal()).view());
            assertEquals(tracker.view().journalEntries(), tracker.journal().size());
        }
    }

    @Test void rejectedPortfolioCandidateNeverPublishesItsJournalEntry() {
        var risk = risk();
        var first = order("first", OwnOrder.Side.BUY);
        assertTrue(risk.reserveNew("A", first).approved());
        var before = risk.snapshot();
        var orders = risk.orders();
        var oldJournal = risk.journal();
        var rejected = order("over-limit", OwnOrder.Side.BUY);
        var decision = risk.reserveNew("A", rejected);
        assertFalse(decision.approved());
        assertEquals(RiskDecision.Reason.MAX_POSITION, decision.reason());
        assertEquals(before, risk.snapshot());
        assertEquals(orders, risk.orders());
        assertEquals(oldJournal, risk.journal());
        var accepted = order("sell", OwnOrder.Side.SELL);
        assertTrue(risk.reserveNew("A", accepted).approved());
        assertEquals(List.of(first), oldJournal);
        assertEquals(List.of(first, accepted), risk.journal());
        assertEquals(risk.orders(), ExecutionJournal.replay(risk.journal()).view().orders());
    }

    @Test void invalidCandidateEventPublishesOnlyTheExplicitRecoveryHalt() {
        var risk = risk();
        var first = order("first", OwnOrder.Side.BUY);
        var token = risk.reserveNew("A", first).reservation().orElseThrow();
        assertEquals(OrderGateway.Outcome.SENT, risk.submit(token));
        var oldJournal = risk.journal();
        var invalid = new OrderUpdate("unknown-ack", OrderUpdate.Kind.ACCEPTED, "missing", "", "ME1", "TEST",
                OwnOrder.Side.BUY, 1, BigDecimal.valueOf(10000), false);
        assertThrows(RuntimeException.class, () -> risk.onEvent(invalid));
        var journal = risk.journal();
        assertEquals(oldJournal, journal.subList(0, oldJournal.size()));
        assertEquals(oldJournal.size() + 1, journal.size());
        assertInstanceOf(ExecutionJournal.Halt.class, journal.getLast());
        assertFalse(journal.contains(invalid));
        assertTrue(risk.reconciliationRequired());
        assertEquals(risk.orders(), ExecutionJournal.replay(journal).view().orders());
        assertEquals(List.of(first), oldJournal);
    }

    @Test void longHistoryMaterializesAndReplaysIterativelyWithAnIndependentFork() {
        var tracker = new OrderLifecycleTracker();
        for (int i = 0; i < 30_000; i++) tracker.on(new ExecutionJournal.Connection((i & 1) != 0));
        var snapshot = tracker.journal();
        var branch = tracker.copy();
        branch.on(new ExecutionJournal.Halt("branch-only"));
        assertEquals(30_000, tracker.view().journalEntries());
        assertEquals(30_001, branch.view().journalEntries());
        assertEquals(30_000, snapshot.size());
        assertEquals(new ExecutionJournal.Connection(false), snapshot.getFirst());
        assertEquals(new ExecutionJournal.Connection(true), snapshot.getLast());
        assertEquals(tracker.view(), ExecutionJournal.replay(snapshot).view());
        assertEquals(branch.view(), ExecutionJournal.replay(branch.journal()).view());
        assertFalse(tracker.reconciliationRequired());
        assertTrue(branch.reconciliationRequired());
    }
}
