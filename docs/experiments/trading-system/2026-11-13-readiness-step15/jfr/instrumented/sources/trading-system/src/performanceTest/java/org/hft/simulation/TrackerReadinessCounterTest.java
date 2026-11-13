package org.hft.simulation;

import org.hft.orders.*;
import org.hft.risk.*;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class TrackerReadinessCounterTest {
    private final BigDecimal price = BigDecimal.valueOf(100);
    private OrderCommand.New order(String id) { return new OrderCommand.New(id, "TEST", OwnOrder.Side.BUY, 4, price); }
    /** Independent full scan verifies the count even when connected/halted masks a wrong boolean. */
    private int check(OrderLifecycleTracker tracker) throws ReflectiveOperationException {
        var view = tracker.view();
        int expected = (int) view.orders().stream().filter(OwnOrder::reconciliationRequired).count();
        var count = OrderLifecycleTracker.class.getDeclaredField("unresolvedOrders"); count.setAccessible(true);
        assertEquals(expected, count.getInt(tracker));
        boolean required = !view.connected() || view.halted() || expected != 0;
        for (int i = 0; i < 3; i++) assertEquals(required, tracker.reconciliationRequired());
        return expected;
    }
    private void deep(OrderLifecycleTracker tracker) throws ReflectiveOperationException {
        check(tracker); var copy = tracker.copy(); check(copy);
        var replay = ExecutionJournal.replay(tracker.journal()); check(replay);
        assertEquals(tracker.view(), copy.view()); assertEquals(tracker.view(), replay.view());
    }
    private void step(OrderLifecycleTracker tracker, ExecutionJournal.Entry event) throws ReflectiveOperationException {
        assertTrue(tracker.on(event)); check(tracker);
    }
    private OrderUpdate update(OrderUpdate.Kind kind, String event, String client, String orig, String root, long qty, BigDecimal px) {
        return new OrderUpdate(event, kind, client, orig, "ME-" + root, "TEST", OwnOrder.Side.BUY, qty, px, false);
    }
    private void ack(OrderLifecycleTracker tracker, String root) throws ReflectiveOperationException {
        step(tracker, update(OrderUpdate.Kind.ACCEPTED, "ack-" + root, root, "", root, 4, price));
    }
    private ExecutionJournal.Reconciliation authority(OwnOrder order) {
        return new ExecutionJournal.Reconciliation(order.rootId(), order.acceptedClOrdId(),
                order.exchangeOrderId().isEmpty() ? "ME-" + order.rootId() : order.exchangeOrderId(),
                order.status() == OwnOrder.Status.PENDING_NEW ? OwnOrder.Status.NEW : order.status(),
                order.orderQty(), order.cumQty(), order.leavesQty(), order.price());
    }

    @Test void lifecycleStreamAndUnknownRejectsMatchFullScanAfterEveryTransition() throws Exception {
        var tracker = new OrderLifecycleTracker();
        for (int i = 0; i < 180; i++) {
            String id = "R" + i, request = "request-" + i;
            var prepared = tracker.prepareNew(order(id)); assertEquals(0, check(tracker));
            tracker.commitNew(prepared); assertEquals(0, check(tracker));
            switch (i % 6) {
                case 0 -> {
                    ack(tracker, id);
                    step(tracker, update(OrderUpdate.Kind.FILL, "part-" + id, id, "", id, 1, price));
                    step(tracker, new OrderCommand.Cancel(request, id));
                    step(tracker, update(OrderUpdate.Kind.CANCEL_PENDING, "pending-" + id, request, id, id, 0, BigDecimal.ZERO));
                    step(tracker, update(OrderUpdate.Kind.REDUCED, "cancel-" + id, id, "", id, 3, BigDecimal.ZERO));
                }
                case 1 -> {
                    ack(tracker, id); step(tracker, new OrderCommand.Replace(request, id, 6, BigDecimal.valueOf(101)));
                    step(tracker, update(OrderUpdate.Kind.FILL, "race-" + id, id, "", id, 1, price));
                    step(tracker, update(OrderUpdate.Kind.REPLACED, "replace-" + id, request, id, id, 5, BigDecimal.valueOf(101)));
                    step(tracker, update(OrderUpdate.Kind.FILL, "done-" + id, request, "", id, 5, BigDecimal.valueOf(101)));
                }
                case 2 -> {
                    var rejected = update(OrderUpdate.Kind.REJECTED, "reject-" + id, id, "", id, 0, BigDecimal.ZERO);
                    step(tracker, rejected); assertFalse(tracker.on(rejected)); check(tracker);
                }
                case 3 -> step(tracker, new ExecutionJournal.LocalNotSent(id));
                case 4, 5 -> {
                    ack(tracker, id); boolean replace = i % 6 == 5;
                    if (replace) {
                        step(tracker, new OrderCommand.Replace("ordinary-" + id, id, 5, price));
                        step(tracker, new OrderReport.CancelReject("ME-" + id, "ordinary-" + id, id,
                                OrderReport.OrdStatus.NEW, OwnOrder.Action.REPLACE, 0));
                    }
                    step(tracker, replace ? new OrderCommand.Replace(request, id, 6, BigDecimal.valueOf(101)) : new OrderCommand.Cancel(request, id));
                    var unknown = new OrderReport.CancelReject("ME-" + id, request, id, OrderReport.OrdStatus.REJECTED,
                            replace ? OwnOrder.Action.REPLACE : OwnOrder.Action.CANCEL, 1);
                    tracker.prepareReport(unknown).orElseThrow(); assertEquals(0, check(tracker)); // Discarded plan not published.
                    tracker.commitReport(tracker.prepareReport(unknown).orElseThrow()); assertEquals(1, check(tracker));
                    assertFalse(tracker.on(unknown)); assertEquals(1, check(tracker));
                    assertThrows(IllegalArgumentException.class, () -> tracker.prepareNew(order("blocked-" + id)));
                    if (replace) step(tracker, new ExecutionJournal.Reconciliation(id, request, "ME-" + id,
                            OwnOrder.Status.NEW, 6, 0, 6, BigDecimal.valueOf(101)));
                    else step(tracker, authority(tracker.order(id)));
                    assertEquals(0, check(tracker));
                    var current = tracker.order(id);
                    step(tracker, update(OrderUpdate.Kind.FILL, "done-" + id, current.acceptedClOrdId(), "", id, current.leavesQty(), current.price()));
                }
            }
            assertEquals(0, check(tracker));
            if (i % 30 == 0) deep(tracker);
        }
        deep(tracker);
    }

    @Test void bulkRecoveryIncludesFlaggedTerminalsAndCopyResumeDoesNotLoseASurvivingFlag() throws Exception {
        var tracker = new OrderLifecycleTracker();
        for (String id : List.of("active", "pending", "filled", "rejected", "unsent", "fill-race")) step(tracker, order(id));
        for (String id : List.of("active", "filled", "fill-race")) ack(tracker, id);
        step(tracker, update(OrderUpdate.Kind.FILL, "fill", "filled", "", "filled", 4, price));
        step(tracker, update(OrderUpdate.Kind.REJECTED, "reject", "rejected", "", "rejected", 0, BigDecimal.ZERO));
        step(tracker, new ExecutionJournal.LocalNotSent("unsent"));
        step(tracker, new OrderCommand.Cancel("cancel-race", "fill-race"));
        step(tracker, update(OrderUpdate.Kind.FILL, "raced", "fill-race", "", "fill-race", 4, price));
        assertTrue(tracker.order("fill-race").pending().isPresent());
        step(tracker, new ExecutionJournal.Connection(false)); assertEquals(3, check(tracker));
        step(tracker, new ExecutionJournal.Connection(true)); assertEquals(3, check(tracker));
        var copy = tracker.copy();
        for (String id : List.of("active", "pending", "fill-race")) step(tracker, authority(tracker.order(id)));
        assertEquals(0, check(tracker)); assertFalse(tracker.reconciliationRequired());
        assertEquals(3, check(copy)); assertTrue(copy.reconciliationRequired());
        step(tracker, new ExecutionJournal.Halt("recover all")); assertEquals(5, check(tracker));
        assertFalse(tracker.order("unsent").reconciliationRequired());
        assertTrue(tracker.order("filled").reconciliationRequired());
        assertThrows(IllegalArgumentException.class, () -> tracker.on(new ExecutionJournal.Resume())); check(tracker);
        for (var order : tracker.view().orders()) if (order.reconciliationRequired()) step(tracker, authority(order));
        assertEquals(0, check(tracker)); assertTrue(tracker.reconciliationRequired()); // Halt still blocks.
        step(tracker, new ExecutionJournal.Resume()); assertFalse(tracker.reconciliationRequired());
        deep(tracker); deep(copy);
    }

    @Test void fillWhileDisconnectedDoesNotClearRecoveryJustBecauseOrderBecameTerminal() throws Exception {
        var tracker = new OrderLifecycleTracker(); step(tracker, order("first")); ack(tracker, "first");
        step(tracker, new ExecutionJournal.Connection(false));
        step(tracker, update(OrderUpdate.Kind.FILL, "done", "first", "", "first", 4, price));
        assertTrue(tracker.order("first").terminal()); assertEquals(1, check(tracker));
        step(tracker, new ExecutionJournal.Connection(true)); assertTrue(tracker.reconciliationRequired());
        assertThrows(IllegalArgumentException.class, () -> tracker.prepareNew(order("blocked")));
        step(tracker, authority(tracker.order("first"))); assertEquals(0, check(tracker));
        step(tracker, new ExecutionJournal.Connection(false)); assertEquals(0, check(tracker));
        assertTrue(tracker.reconciliationRequired());
        step(tracker, new ExecutionJournal.Connection(true)); assertFalse(tracker.reconciliationRequired()); deep(tracker);
    }

    @Test void staleForeignAndRejectedAuthorityCannotPublishCounterChanges() throws Exception {
        var tracker = new OrderLifecycleTracker(); step(tracker, order("first")); ack(tracker, "first");
        step(tracker, new OrderCommand.Cancel("cancel", "first"));
        var unknown = new OrderReport.CancelReject("ME-first", "cancel", "first", OrderReport.OrdStatus.REJECTED, OwnOrder.Action.CANCEL, 1);
        var prepared = tracker.prepareReport(unknown).orElseThrow(); var copy = tracker.copy();
        assertThrows(IllegalArgumentException.class, () -> copy.commitReport(prepared)); assertEquals(0, check(copy));
        step(tracker, order("other"));
        assertThrows(IllegalStateException.class, () -> tracker.commitReport(prepared)); assertEquals(0, check(tracker));
        step(tracker, unknown); assertEquals(1, check(tracker));
        var before = tracker.view(); var journal = tracker.journal();
        assertThrows(IllegalArgumentException.class, () -> tracker.on(new ExecutionJournal.Reconciliation("first", "first", "ME-first",
                OwnOrder.Status.NEW, 5, 0, 5, price)));
        assertEquals(before, tracker.view()); assertEquals(journal, tracker.journal()); assertEquals(1, check(tracker));
        step(tracker, authority(tracker.order("first"))); assertFalse(tracker.reconciliationRequired());
        deep(tracker); deep(copy);
    }

    @Test void riskAccountingFailureAfterCandidateResumeDoesNotPublishAFalselyReadyTracker() throws Exception {
        var budget = new RiskLimits.Budget(100, Long.MAX_VALUE, 100, Long.MAX_VALUE);
        var risk = new PreTradeRiskManager(new RiskLimits(budget, Map.of("A", budget), Map.of("TEST", budget), Long.MAX_VALUE, 0),
                token -> { token.verifyDispatch(); return OrderGateway.Outcome.SENT; }, () -> 0);
        risk.tradingReady(true); risk.marketData("TEST", new PreTradeRiskManager.MarketData(1_000_000, 1_000_000, 0, true));
        var token = risk.reserveNew("A", new OrderCommand.New("first", "TEST", OwnOrder.Side.SELL, 1, price)).reservation().orElseThrow();
        risk.submit(token); risk.onEvent(new ExecutionJournal.Connection(false)); risk.onEvent(new ExecutionJournal.Connection(true));
        var before = risk.snapshot(); var orders = risk.orders(); var journal = risk.journal();
        assertThrows(ArithmeticException.class, () -> risk.reconcile(List.of(new ExecutionJournal.Reconciliation("first", "first", "ME-first",
                OwnOrder.Status.NEW, 1, 0, 1, new BigDecimal("100000000000000000000")))));
        assertEquals(before, risk.snapshot()); assertEquals(orders, risk.orders()); assertEquals(journal, risk.journal());
        assertTrue(risk.reconciliationRequired());
        var field = PreTradeRiskManager.class.getDeclaredField("tracker"); field.setAccessible(true);
        assertEquals(1, check((OrderLifecycleTracker) field.get(risk)));
        assertEquals(RiskDecision.Reason.RECONCILIATION_REQUIRED, risk.reserveNew("A", order("blocked")).reason());
        risk.reconcile(List.of(new ExecutionJournal.Reconciliation("first", "first", "ME-first", OwnOrder.Status.NEW, 1, 0, 1, price)));
        assertEquals(0, check((OrderLifecycleTracker) field.get(risk))); assertFalse(risk.reconciliationRequired());
    }
}
