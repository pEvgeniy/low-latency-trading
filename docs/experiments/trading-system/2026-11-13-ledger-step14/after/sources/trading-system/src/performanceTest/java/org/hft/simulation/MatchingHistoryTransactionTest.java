package org.hft.simulation;

import org.hft.matching.*;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Set;

import static org.hft.matching.MatchingOrder.Side.*;
import static org.junit.jupiter.api.Assertions.*;

class MatchingHistoryTransactionTest {
    private MatchingEngine engine(AllocationPolicy policy) { return new MatchingEngine("TEST", policy); }
    private MatchingCommand.NewOrder order(String request, long id, String participant, MatchingOrder.Side side, long price, long qty) {
        return new MatchingCommand.NewOrder(request, id, participant, side, price, qty);
    }
    private MatchResult both(MatchingEngine actual, MatchingEngine control, MatchingCommand command) {
        var expected = control.apply(command); var result = actual.apply(command);
        assertEquals(expected, result); assertEquals(control.snapshot(), actual.snapshot());
        actual.assertInvariants(); control.assertInvariants();
        assertTrue(actual.publishNext(batch -> assertSame(result, batch)));
        assertTrue(control.publishNext(batch -> assertSame(expected, batch)));
        return result;
    }
    private Object field(Object owner, String name) throws ReflectiveOperationException {
        var f = owner.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(owner);
    }
    private record Observation(MatchingEngineSnapshot book, List<MatchResult> pending, Set<?> ids, Set<?> requests,
                               List<Object> counters, boolean publicationFailed) { }
    private Observation observe(MatchingEngine engine) throws ReflectiveOperationException {
        var state = field(engine, "state");
        assertEquals(0L, field(state, "pendingNewId"));
        return new Observation(engine.snapshot(), engine.pendingResults(), Set.copyOf((Set<?>) field(state, "usedIds")),
                Set.copyOf((Set<?>) field(state, "requests")), List.of(field(state, "nextEvent"), field(state, "nextTrade"),
                field(state, "nextPriority"), field(state, "nextBatch")), engine.publicationFailed());
    }
    private void unchanged(MatchingEngine engine, Observation before) throws ReflectiveOperationException {
        assertEquals(before, observe(engine)); engine.assertInvariants();
    }

    @Test void terminalIdsAndAllRequestKindsRemainDeduplicatedForTheEpoch() throws Exception {
        var actual = engine(new FifoAllocationPolicy()); var control = engine(new FifoAllocationPolicy());
        both(actual, control, order("new", 1, "P", BUY, 90, 1));
        both(actual, control, new MatchingCommand.ReplaceOrder("replace", 1, "P", 90, 1));
        both(actual, control, new MatchingCommand.CancelOrder("cancel", 1, "P"));
        var empty = observe(actual);
        assertThrows(IllegalArgumentException.class, () -> actual.apply(order("retry", 1, "P", BUY, 90, 1)));
        for (String request : List.of("new", "replace", "cancel"))
            assertThrows(IllegalArgumentException.class, () -> actual.apply(order(request, 2, "P", BUY, 90, 1)));
        unchanged(actual, empty);
        both(actual, control, order("retry", 2, "P", BUY, 90, 1)); // Rejected requests/IDs were not consumed.
        both(actual, control, order("new", 3, "Q", SELL, 110, 1)); // Request namespace is participant-scoped.
        both(actual, control, order("take", 4, "P", SELL, 90, 1));
        var filled = observe(actual);
        for (long id : new long[]{2, 4})
            assertThrows(IllegalArgumentException.class, () -> actual.apply(order("after-fill", id, "P", BUY, 89, 1)));
        unchanged(actual, filled);
        both(actual, control, order("after-fill", 5, "P", BUY, 89, 1));
    }

    @Test void lateProRataOverflowDiscardsEarlierPriceFillsForNewAndReplace() throws Exception {
        for (boolean replace : List.of(false, true)) {
            var actual = engine(new ProRataAllocationPolicy()); var control = engine(new ProRataAllocationPolicy());
            both(actual, control, order("small", 1, "S", SELL, 100, 1));
            both(actual, control, order("huge", 2, "S", SELL, 101, Long.MAX_VALUE - 1));
            if (replace) both(actual, control, order("resting", 10, "B", BUY, 90, 1));
            MatchingCommand failed = replace ? new MatchingCommand.ReplaceOrder("move", 10, "B", 101, 4)
                    : order("move", 3, "B", BUY, 101, 4);
            var before = observe(actual);
            // First price fully fills; at the second price (MAX-1)*3 overflows in Pro-Rata.
            assertThrows(ArithmeticException.class, () -> actual.apply(failed));
            unchanged(actual, before);
            if (replace) {
                both(actual, control, new MatchingCommand.ReplaceOrder("move", 10, "B", 90, 2));
                assertEquals(1, both(actual, control, order("trade", 3, "B", BUY, 100, 1)).trades().getFirst().tradeId());
            } else {
                both(actual, control, order("move", 3, "B", BUY, 99, 4));
                assertEquals(1, both(actual, control, order("trade", 4, "S", SELL, 99, 1)).trades().getFirst().tradeId());
            }
        }
    }

    @Test void levelAggregateOverflowDoesNotConsumeNewIdRequestOrCounters() throws Exception {
        var actual = engine(new FifoAllocationPolicy()); var control = engine(new FifoAllocationPolicy());
        both(actual, control, order("full", 1, "P", BUY, 90, Long.MAX_VALUE));
        var before = observe(actual);
        assertThrows(ArithmeticException.class, () -> actual.apply(order("overflow", 2, "P", BUY, 90, 1)));
        unchanged(actual, before);
        both(actual, control, order("overflow", 2, "P", BUY, 89, 1));
    }

    @Test void policyFailureAfterAnEarlierFillDoesNotLeakHistoryOrEvents() throws Exception {
        for (boolean throwException : List.of(false, true)) {
            AllocationPolicy policy = (level, incoming) -> {
                if (level.priceTicks() == 101) {
                    if (throwException) throw new IllegalStateException("synthetic policy failure");
                    return new AllocationResult(List.of(new AllocationResult.Allocation(999, 1)));
                }
                return new FifoAllocationPolicy().allocate(level, incoming);
            };
            var actual = engine(policy); var control = engine(new FifoAllocationPolicy());
            both(actual, control, order("first", 1, "S", SELL, 100, 1));
            both(actual, control, order("second", 2, "S", SELL, 101, 2));
            var before = observe(actual);
            var error = assertThrows(RuntimeException.class, () -> actual.apply(order("retry", 3, "B", BUY, 101, 2)));
            if (throwException) assertInstanceOf(IllegalStateException.class, error);
            else assertInstanceOf(IllegalArgumentException.class, error);
            unchanged(actual, before);
            assertEquals(1, both(actual, control, order("retry", 3, "B", BUY, 100, 1)).trades().getFirst().tradeId());
        }
    }

    @Test void batchCounterOverflowAfterMatchingAndVerificationLeavesBothHistoriesUnchanged() throws Exception {
        var actual = engine(new FifoAllocationPolicy()); var control = engine(new FifoAllocationPolicy());
        both(actual, control, order("rest", 1, "S", SELL, 100, 1));
        var state = field(actual, "state");
        var batch = state.getClass().getDeclaredField("nextBatch"); batch.setAccessible(true);
        long old = batch.getLong(state); batch.setLong(state, Long.MAX_VALUE);
        var before = observe(actual);
        var command = order("retry", 2, "B", BUY, 100, 1);
        assertThrows(ArithmeticException.class, () -> actual.apply(command));
        unchanged(actual, before);
        batch.setLong(state, old);
        assertEquals(1, both(actual, control, command).trades().getFirst().tradeId());
    }

    @Test void fullOutboxAndPartialPublicationFailureDoNotReserveBlockedRequests() throws Exception {
        var actual = new MatchingEngine("TEST", 1, new FifoAllocationPolicy());
        var control = new MatchingEngine("TEST", 1, new FifoAllocationPolicy());
        var seed = order("rest", 1, "S", SELL, 100, 1);
        var retained = actual.apply(seed); var expected = control.apply(seed); assertEquals(expected, retained);
        var command = order("blocked", 2, "B", BUY, 90, 1);
        var full = observe(actual);
        assertThrows(IllegalStateException.class, () -> actual.apply(command)); unchanged(actual, full);
        assertThrows(IllegalStateException.class, () -> actual.publishNext(batch -> { throw new IllegalStateException("partial sink"); }));
        var failed = observe(actual);
        assertThrows(IllegalStateException.class, () -> actual.apply(command)); unchanged(actual, failed);
        assertTrue(actual.publishNext(batch -> assertSame(retained, batch)));
        assertTrue(control.publishNext(batch -> assertSame(expected, batch)));
        assertFalse(actual.publicationFailed());
        both(actual, control, command);
    }
}
