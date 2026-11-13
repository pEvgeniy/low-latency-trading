package org.hft.simulation;

import org.hft.orders.*;
import org.hft.risk.*;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class PreparedReportTest {
    private final BigDecimal price = BigDecimal.valueOf(10000);
    private OrderCommand.New order(String id) { return new OrderCommand.New(id, "TEST", OwnOrder.Side.BUY, 10, price); }
    private OrderUpdate ack(String eventId) {
        return new OrderUpdate(eventId, OrderUpdate.Kind.ACCEPTED, "first", "", "ME1", "TEST", OwnOrder.Side.BUY, 10, price, false);
    }
    private PreTradeRiskManager risk() {
        var budget = new RiskLimits.Budget(100, Long.MAX_VALUE, 100, Long.MAX_VALUE);
        var risk = new PreTradeRiskManager(new RiskLimits(budget, Map.of("A", budget), Map.of("TEST", budget),
                Long.MAX_VALUE, 10_000_000), token -> { token.verifyDispatch(); return OrderGateway.Outcome.SENT; }, () -> 0);
        risk.tradingReady(true);
        risk.marketData("TEST", new PreTradeRiskManager.MarketData(99_900_000, 100_100_000, 0, true));
        return risk;
    }

    @Test void discardedPreparationDoesNotPublishOrderDedupOrJournalAndPreviewIsDetached() {
        var tracker = new OrderLifecycleTracker(); tracker.on(order("first"));
        var before = tracker.view(); var journal = tracker.journal(); var ack = ack("ack");
        var discarded = tracker.prepareReport(ack).orElseThrow();
        var preview = discarded.orders();
        assertEquals(OwnOrder.Status.NEW, preview.getFirst().status());
        assertThrows(UnsupportedOperationException.class, () -> preview.clear());
        assertEquals(before, tracker.view()); assertEquals(journal, tracker.journal());
        var prepared = tracker.prepareReport(ack).orElseThrow(); // The discarded candidate consumed no ID.
        var fork = tracker.copy(); tracker.commitReport(prepared);
        assertEquals(before, fork.view());
        assertEquals(preview, tracker.view().orders());
        assertTrue(tracker.prepareReport(ack).isEmpty()); assertFalse(tracker.on(ack));
        assertThrows(IllegalStateException.class, () -> tracker.commitReport(prepared));
        var unchanged = tracker.view();
        var conflict = new OrderUpdate("ack", OrderUpdate.Kind.ACCEPTED, "first", "", "ME1", "TEST", OwnOrder.Side.BUY, 9, price, false);
        assertThrows(IllegalArgumentException.class, () -> tracker.prepareReport(conflict));
        assertEquals(unchanged, tracker.view());
        assertEquals(tracker.view(), ExecutionJournal.replay(tracker.journal()).view());
        assertEquals(1, journal.size());
    }

    @Test void foreignAndStalePlansFailBeforeAnyPublication() {
        var tracker = new OrderLifecycleTracker(); tracker.on(order("first"));
        var plan = tracker.prepareReport(ack("ack")).orElseThrow();
        var foreign = tracker.copy(); var before = foreign.view();
        assertThrows(IllegalArgumentException.class, () -> foreign.commitReport(plan));
        assertEquals(before, foreign.view());
        tracker.on(order("other"));
        var changed = tracker.view(); var journal = tracker.journal();
        assertThrows(IllegalStateException.class, () -> tracker.commitReport(plan));
        assertThrows(IllegalStateException.class, plan::orders);
        assertEquals(changed, tracker.view()); assertEquals(journal, tracker.journal());
        tracker.commitReport(tracker.prepareReport(ack("ack")).orElseThrow());
        assertEquals(OwnOrder.Status.NEW, tracker.order("first").status());
        assertEquals(OwnOrder.Status.PENDING_NEW, tracker.order("other").status());
    }

    @Test void fixAcceptanceTradeAndCancelRejectRetainDeduplicationAndReplay() {
        var tracker = new OrderLifecycleTracker(); tracker.on(order("first"));
        var accepted = new OrderReport.ExecutionReport("E1", "ME1", "first", "", "TEST", OwnOrder.Side.BUY,
                OrderReport.ExecType.NEW, OrderReport.OrdStatus.NEW, 10, 0, 10, price, 0, BigDecimal.ZERO);
        tracker.commitReport(tracker.prepareReport(accepted).orElseThrow());
        var fill = new OrderReport.ExecutionReport("E2", "ME1", "first", "", "TEST", OwnOrder.Side.BUY,
                OrderReport.ExecType.TRADE, OrderReport.OrdStatus.PARTIALLY_FILLED, 10, 1, 9, price, 1, price);
        var plan = tracker.prepareReport(fill).orElseThrow();
        assertEquals(0, tracker.order("first").cumQty());
        tracker.commitReport(plan); assertEquals(1, tracker.order("first").cumQty());
        assertFalse(tracker.on(fill));
        tracker.on(new OrderCommand.Cancel("cancel", "first"));
        var rejected = new OrderReport.CancelReject("ME1", "cancel", "first", OrderReport.OrdStatus.PARTIALLY_FILLED, OwnOrder.Action.CANCEL, 0);
        tracker.commitReport(tracker.prepareReport(rejected).orElseThrow());
        assertTrue(tracker.order("first").pending().isEmpty()); assertFalse(tracker.on(rejected));
        tracker.on(new OrderCommand.Cancel("unknown-cancel", "first"));
        var unknown = new OrderReport.CancelReject("ME1", "unknown-cancel", "first", OrderReport.OrdStatus.REJECTED, OwnOrder.Action.CANCEL, 1);
        var uncertainty = tracker.prepareReport(unknown).orElseThrow();
        assertTrue(uncertainty.orders().getFirst().reconciliationRequired());
        assertFalse(tracker.reconciliationRequired());
        tracker.commitReport(uncertainty);
        assertTrue(tracker.reconciliationRequired()); assertTrue(tracker.order("first").pending().isPresent());
        assertEquals(tracker.view(), ExecutionJournal.replay(tracker.journal()).view());
    }

    @Test void accountingFailureAfterValidPreparationDoesNotPublishTheReport() {
        var risk = risk();
        var command = new OrderCommand.New("sell", "TEST", OwnOrder.Side.SELL, 1, price);
        var token = risk.reserveNew("A", command).reservation().orElseThrow(); risk.submit(token);
        var before = risk.snapshot(); var journal = risk.journal();
        var report = new OrderUpdate("too-large", OrderUpdate.Kind.ACCEPTED, "sell", "", "ME1", "TEST",
                OwnOrder.Side.SELL, 1, new BigDecimal("100000000000000000000"), false);
        // SELL price improvement is valid lifecycle input, but fixed-point accounting cannot represent it.
        assertThrows(ArithmeticException.class, () -> risk.onEvent(report));
        assertEquals(OwnOrder.Status.PENDING_NEW, risk.order("sell").status());
        assertEquals(price.stripTrailingZeros(), risk.order("sell").price());
        assertEquals(before.positions(), risk.snapshot().positions());
        assertEquals(before.global(), risk.snapshot().global());
        assertEquals(before.reservations(), risk.snapshot().reservations());
        assertEquals(journal, risk.journal().subList(0, journal.size()));
        assertEquals(journal.size() + 1, risk.journal().size());
        assertInstanceOf(ExecutionJournal.Halt.class, risk.journal().getLast());
        assertFalse(risk.journal().contains(report)); assertTrue(risk.reconciliationRequired());
        assertEquals(risk.orders(), ExecutionJournal.replay(risk.journal()).view().orders());
    }

    @Test void riskDuplicateIsNoOpAndConflictingReportAddsOnlyRecoveryHalt() {
        var risk = risk(); var token = risk.reserveNew("A", order("first")).reservation().orElseThrow(); risk.submit(token);
        var accepted = ack("ack"); assertTrue(risk.onEvent(accepted));
        var before = risk.snapshot(); var journal = risk.journal();
        assertFalse(risk.onEvent(accepted)); assertEquals(before, risk.snapshot()); assertEquals(journal, risk.journal());
        var conflict = new OrderUpdate("ack", OrderUpdate.Kind.ACCEPTED, "first", "", "ME1", "TEST", OwnOrder.Side.BUY, 9, price, false);
        assertThrows(IllegalArgumentException.class, () -> risk.onEvent(conflict));
        assertEquals(journal, risk.journal().subList(0, journal.size()));
        assertEquals(journal.size() + 1, risk.journal().size());
        assertInstanceOf(ExecutionJournal.Halt.class, risk.journal().getLast());
        assertEquals(before.positions(), risk.snapshot().positions()); assertFalse(risk.journal().contains(conflict));
    }
}
