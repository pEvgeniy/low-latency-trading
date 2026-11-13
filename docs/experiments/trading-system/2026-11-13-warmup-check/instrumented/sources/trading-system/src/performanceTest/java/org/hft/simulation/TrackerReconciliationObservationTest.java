package org.hft.simulation;

import org.hft.orders.ExecutionJournal;
import org.hft.orders.OrderCommand;
import org.hft.orders.OrderLifecycleTracker;
import org.hft.orders.OwnOrder;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

class TrackerReconciliationObservationTest {
    private void assertReadOnly(OrderLifecycleTracker tracker, boolean expected) {
        var view = tracker.view();
        var journal = tracker.journal();
        boolean formerPredicate = !view.connected() || view.halted()
                || view.orders().stream().anyMatch(OwnOrder::reconciliationRequired);
        assertEquals(expected, formerPredicate);
        for (int i = 0; i < 10; i++) assertEquals(formerPredicate, tracker.reconciliationRequired());
        assertEquals(view, tracker.view());
        assertEquals(journal, tracker.journal());
        assertEquals(expected, tracker.copy().reconciliationRequired());
        assertEquals(expected, ExecutionJournal.replay(journal).reconciliationRequired());
    }

    private OrderCommand.New order(String id) {
        return new OrderCommand.New(id, "TEST", OwnOrder.Side.BUY, 10, BigDecimal.valueOf(100));
    }

    @Test void emptyTrackerHonorsConnectionAndHaltWithoutAnyOrders() {
        var tracker = new OrderLifecycleTracker();
        assertReadOnly(tracker, false);
        tracker.on(new ExecutionJournal.Connection(false));
        assertReadOnly(tracker, true);
        tracker.on(new ExecutionJournal.Connection(true));
        assertReadOnly(tracker, false);
        tracker.on(new ExecutionJournal.Halt("protocol"));
        assertReadOnly(tracker, true);
        tracker.on(new ExecutionJournal.Resume());
        assertReadOnly(tracker, false);
    }

    @Test void reconnectStillRequiresOrderAuthorityUntilEachFlagIsCleared() {
        var tracker = new OrderLifecycleTracker();
        tracker.on(order("first"));
        tracker.on(order("last"));
        assertReadOnly(tracker, false); // Pending New itself does not imply reconciliation.
        var beforeDisconnect = tracker.view();
        tracker.on(new ExecutionJournal.Connection(false));
        assertReadOnly(tracker, true);
        tracker.on(new ExecutionJournal.Connection(true));
        assertReadOnly(tracker, true); // Connected, not halted, but per-order recovery flags remain.
        tracker.on(new ExecutionJournal.Reconciliation("first", "first", "ME1", OwnOrder.Status.NEW,
                10, 0, 10, BigDecimal.valueOf(100)));
        assertReadOnly(tracker, true); // Must scan past the healthy first order to the flagged last one.
        tracker.on(new ExecutionJournal.Reconciliation("last", "last", "ME2", OwnOrder.Status.NEW,
                10, 0, 10, BigDecimal.valueOf(100)));
        assertReadOnly(tracker, false);
        assertTrue(beforeDisconnect.orders().stream().noneMatch(OwnOrder::reconciliationRequired));
        assertTrue(beforeDisconnect.orders().stream().allMatch(o -> o.status() == OwnOrder.Status.PENDING_NEW));
    }

    @Test void localNotSentProofDoesNotMaskAccountHaltAndResumeRemovesOnlyTheHalt() {
        var tracker = new OrderLifecycleTracker();
        tracker.on(order("unsent"));
        tracker.on(new ExecutionJournal.LocalNotSent("unsent"));
        assertReadOnly(tracker, false);
        tracker.on(new ExecutionJournal.Halt("protocol"));
        assertFalse(tracker.order("unsent").reconciliationRequired());
        assertReadOnly(tracker, true);
        tracker.on(new ExecutionJournal.Resume());
        assertReadOnly(tracker, false);
    }
}
