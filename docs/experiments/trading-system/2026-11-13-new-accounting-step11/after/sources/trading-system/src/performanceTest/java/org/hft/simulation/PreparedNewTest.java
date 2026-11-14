package org.hft.simulation;

import org.hft.orders.*;
import org.hft.risk.*;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PreparedNewTest {
    private OrderCommand.New order(String id) {
        return new OrderCommand.New(id, "TEST", OwnOrder.Side.BUY, 10, BigDecimal.TEN);
    }

    @Test void discardedPlanLeavesIdsJournalAndExistingForkUnchanged() {
        var tracker = new OrderLifecycleTracker();
        tracker.on(order("first"));
        var before = tracker.view(); var journal = tracker.journal(); var fork = tracker.copy();
        var discarded = tracker.prepareNew(order("second"));
        var preview = discarded.orders();
        assertEquals(2, preview.size());
        assertEquals("first", preview.getFirst().rootId());
        assertEquals("second", preview.getLast().rootId());
        assertThrows(UnsupportedOperationException.class, preview::clear);
        assertEquals(before, tracker.view()); assertEquals(journal, tracker.journal());
        tracker.commitNew(tracker.prepareNew(order("second")));
        assertEquals(preview, tracker.view().orders());
        assertEquals(before, fork.view()); assertEquals(journal, fork.journal());
        assertEquals(2, tracker.journal().size());
        assertEquals(tracker.view(), ExecutionJournal.replay(tracker.journal()).view());
        assertThrows(IllegalStateException.class, () -> tracker.commitNew(discarded));
        assertThrows(IllegalStateException.class, discarded::orders);
        assertThrows(IllegalStateException.class, discarded::order);
        assertThrows(IllegalArgumentException.class, () -> tracker.prepareNew(order("second")));
    }

    @Test void foreignPlansAndInterveningConnectionOrHaltCannotPublish() {
        var tracker = new OrderLifecycleTracker();
        var plan = tracker.prepareNew(order("first"));
        var foreign = tracker.copy(); var before = foreign.view();
        assertThrows(IllegalArgumentException.class, () -> foreign.commitNew(plan));
        assertEquals(before, foreign.view());
        tracker.on(new ExecutionJournal.Connection(false));
        var disconnected = tracker.view(); var journal = tracker.journal();
        assertThrows(IllegalStateException.class, () -> tracker.commitNew(plan));
        assertThrows(IllegalArgumentException.class, () -> tracker.prepareNew(order("first")));
        assertEquals(disconnected, tracker.view()); assertEquals(journal, tracker.journal());
        tracker.on(new ExecutionJournal.Connection(true));
        var second = tracker.prepareNew(order("first"));
        tracker.on(new ExecutionJournal.Halt("test"));
        var halted = tracker.view();
        assertThrows(IllegalStateException.class, () -> tracker.commitNew(second));
        assertThrows(IllegalArgumentException.class, () -> tracker.prepareNew(order("first")));
        assertEquals(halted, tracker.view());
    }

    @Test void usedCancelReferenceCannotBeReusedAsANewRoot() {
        var tracker = new OrderLifecycleTracker(); tracker.on(order("first"));
        tracker.on(new OrderUpdate("ack", OrderUpdate.Kind.ACCEPTED, "first", "", "ME1", "TEST",
                OwnOrder.Side.BUY, 10, BigDecimal.TEN, false));
        tracker.on(new OrderCommand.Cancel("cancel", "first"));
        var before = tracker.view(); var journal = tracker.journal();
        assertThrows(IllegalArgumentException.class, () -> tracker.prepareNew(order("cancel")));
        assertEquals(before, tracker.view()); assertEquals(journal, tracker.journal());
        tracker.on(new OrderUpdate("cancelled", OrderUpdate.Kind.REDUCED, "first", "", "ME1", "TEST",
                OwnOrder.Side.BUY, 10, BigDecimal.ZERO, false));
        tracker.on(order("next"));
        assertEquals(tracker.view(), ExecutionJournal.replay(tracker.journal()).view());
    }

    @Test void fullAccountingOverflowDiscardsNewAndAllowsRetryAfterRelease() {
        long units = Long.MAX_VALUE / 2 + 1;
        var price = BigDecimal.valueOf(units, 4);
        var budget = new RiskLimits.Budget(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE);
        var risk = new PreTradeRiskManager(new RiskLimits(budget, Map.of("A", budget), Map.of("TEST", budget),
                Long.MAX_VALUE, 0), token -> { token.verifyDispatch(); return OrderGateway.Outcome.SENT; }, () -> 0);
        risk.tradingReady(true);
        risk.marketData("TEST", new PreTradeRiskManager.MarketData(units, units, 0, true));
        var first = risk.reserveNew("A", new OrderCommand.New("first", "TEST", OwnOrder.Side.BUY, 1, price))
                .reservation().orElseThrow();
        var snapshot = risk.snapshot(); var orders = risk.orders(); var journal = risk.journal();
        var command = new OrderCommand.New("second", "TEST", OwnOrder.Side.BUY, 1, price);
        assertEquals(RiskDecision.Reason.ARITHMETIC_OVERFLOW, risk.reserveNew("A", command).reason());
        assertEquals(snapshot, risk.snapshot()); assertEquals(orders, risk.orders()); assertEquals(journal, risk.journal());
        risk.releaseIfSafe(first);
        var second = risk.reserveNew("A", command).reservation().orElseThrow();
        assertEquals(OrderGateway.Outcome.SENT, risk.submit(second));
        assertEquals(1, snapshot.orders().size());
        assertEquals(risk.orders(), ExecutionJournal.replay(risk.journal()).view().orders());
    }
}
