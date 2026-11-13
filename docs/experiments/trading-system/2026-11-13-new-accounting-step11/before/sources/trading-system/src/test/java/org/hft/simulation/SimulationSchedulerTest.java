package org.hft.simulation;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SimulationSchedulerTest {
    @Test
    void stableTimestampThenEnqueueOrderAndSortedDetachedSnapshot() {
        var q = new SimulationScheduler<String>(4, 10);
        q.schedule("last", "T", "3", 2);
        q.schedule("first", "T", "1", 1);
        q.schedule("second", "T", "2", 1);
        var snapshot = q.snapshot();
        assertEquals(List.of("first", "second", "last"), snapshot.queued().stream().map(SimulationScheduler.Event::payload).toList());
        assertEquals("first", q.next().payload());
        assertEquals("second", q.next().payload());
        assertEquals("last", q.next().payload());
        assertEquals(3, snapshot.queued().size());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.queued().clear());
    }

    @Test
    void pastAndUnsafeAdvanceAreRejectedWithoutMutation() {
        var q = new SimulationScheduler<String>(4, 10);
        q.advanceTo(10);
        q.schedule("a", "T", "a", 20);
        var before = q.snapshot();
        assertThrows(IllegalArgumentException.class, () -> q.schedule("b", "T", "b", 9));
        assertThrows(IllegalArgumentException.class, () -> q.advanceTo(21));
        assertEquals(before, q.snapshot());
    }

    @Test
    void queueOverflowNeverDiscardsAnAdmittedEvent() {
        var q = new SimulationScheduler<String>(1, 10);
        q.schedule("a", "T", "a", 0);
        var before = q.snapshot();
        assertTrue(assertThrows(IllegalStateException.class, () -> q.schedule("b", "T", "b", 0)).getMessage().contains("capacity"));
        assertEquals(before, q.snapshot());
    }

    @Test
    void eventLimitStopsSelfSchedulingLoopWithDiagnostics() {
        var q = new SimulationScheduler<String>(2, 3);
        q.schedule("a", "T", "a", 0);
        for (int i = 0; i < 3; i++) {
            q.next();
            q.schedule("a", "T", "a", 0);
        }
        String message = assertThrows(IllegalStateException.class, q::next).getMessage();
        assertTrue(message.contains("processed=3"));
        assertTrue(message.contains("head="));
        assertEquals(1, q.size());
    }

    @Test
    void boundedDrainAndReplay() {
        var a = new SimulationScheduler<Integer>(100, 100);
        var b = new SimulationScheduler<Integer>(100, 100);
        for (int i = 0; i < 100; i++) {
            a.schedule(i, "T", "", i % 7);
            b.schedule(i, "T", "", i % 7);
        }
        var values = new ArrayList<SimulationScheduler.Event<Integer>>();
        assertEquals(3, a.drain(3, values::add));
        assertEquals(97, a.drain(100, values::add));
        var other = new ArrayList<SimulationScheduler.Event<Integer>>();
        b.drain(100, other::add);
        assertEquals(values, other);
        assertFalse(a.hasNext());
    }

    @Test
    void logicalTimeAndSequenceOverflowAreCheckedBeforeQueueMutation() {
        var q = new SimulationScheduler<String>(2, 10, Long.MAX_VALUE, 0);
        assertThrows(ArithmeticException.class, () -> q.after(1));
        assertEquals(0, q.size());
        var s = new SimulationScheduler<String>(2, 10, 0, Long.MAX_VALUE);
        assertThrows(ArithmeticException.class, () -> s.schedule("x", "T", "x", 0));
        assertEquals(0, s.size());
    }
}
