package org.hft.experiments.matching;

import org.hft.experiments.fix.ExecutionJournal;
import org.hft.experiments.fix.OwnOrder;
import org.hft.experiments.matching.adapters.MarketDataOutputAdapter;
import org.hft.experiments.matching.adapters.OwnOrderOutputAdapter;
import org.hft.experiments.orderbook.L2Projection;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.hft.experiments.matching.MatchingOrder.Side.*;
import static org.hft.experiments.matching.MatchingTest.n;
import static org.junit.jupiter.api.Assertions.*;

class ProRataMatchingTest {
    private static final class Harness {
        final MatchingEngine engine;
        final MarketDataOutputAdapter md = new MarketDataOutputAdapter("TEST");
        final OwnOrderOutputAdapter buyer = new OwnOrderOutputAdapter("B", "TEST"), seller = new OwnOrderOutputAdapter("S", "TEST");
        final List<MatchResult> results = new ArrayList<>();
        Harness(AllocationPolicy policy) { engine = new MatchingEngine("TEST", policy); }
        MatchResult apply(MatchingCommand command) {
            var result = engine.apply(command); results.add(result);
            assertTrue(engine.publishNext(batch -> { md.onResult(batch); buyer.onResult(batch); seller.onResult(batch); }));
            check(); return result;
        }
        void check() {
            engine.assertInvariants(); var expected = MarketDataOutputAdapter.project(engine.snapshot());
            assertEquals(expected, md.snapshot()); assertEquals(new L2Projection(expected).snapshot(), md.l2());
            long bought = buyer.view().orders().stream().mapToLong(OwnOrder::cumQty).sum();
            long sold = seller.view().orders().stream().mapToLong(OwnOrder::cumQty).sum(); assertEquals(bought, sold);
        }
    }
    private static Harness three(AllocationPolicy policy) {
        var h = new Harness(policy); h.apply(n(1, SELL, 101, 30)); h.apply(n(2, SELL, 101, 50)); h.apply(n(3, SELL, 101, 20)); return h;
    }
    private static List<Long> tradeQuantities(MatchResult result) { return result.trades().stream().map(Trade::quantity).toList(); }

    @Test void incoming37HasEqualPriceVolumeButDifferentL3AndL2OrderCountsUnderTwoPolicies() {
        var fifo = three(new FifoAllocationPolicy()); var pro = three(new ProRataAllocationPolicy());
        var f = fifo.apply(n(4, BUY, 101, 37)); var p = pro.apply(n(4, BUY, 101, 37));
        assertEquals(List.of(30L, 7L), tradeQuantities(f)); assertEquals(List.of(12L, 18L, 7L), tradeQuantities(p));
        assertNotEquals(fifo.md.snapshot(), pro.md.snapshot());
        assertEquals(63, fifo.md.l2().asks().getFirst().totalQuantity()); assertEquals(63, pro.md.l2().asks().getFirst().totalQuantity());
        assertEquals(2, fifo.md.l2().asks().getFirst().orderCount()); assertEquals(3, pro.md.l2().asks().getFirst().orderCount());
        assertEquals(37, fifo.buyer.order("N4").cumQty()); assertEquals(37, pro.buyer.order("N4").cumQty());
        assertEquals(12, pro.seller.order("N1").cumQty()); assertEquals(18, pro.seller.order("N2").cumQty());
        assertEquals(7, pro.seller.order("N3").cumQty());
    }

    @Test void incoming17ProducesDifferentL3AndIdenticalFullL2IncludingOrderCount() {
        var fifo = three(new FifoAllocationPolicy()); var pro = three(new ProRataAllocationPolicy());
        fifo.apply(n(4, BUY, 101, 17)); pro.apply(n(4, BUY, 101, 17));
        assertNotEquals(fifo.md.snapshot(), pro.md.snapshot()); assertEquals(fifo.md.l2(), pro.md.l2());
        assertEquals(17, fifo.buyer.order("N4").cumQty()); assertEquals(17, pro.buyer.order("N4").cumQty());
    }

    @Test void incoming150FillsWhole100AndOnlyResidual50RestsAtOwnLimit() {
        var h = three(new ProRataAllocationPolicy()); var result = h.apply(n(4, BUY, 102, 150));
        assertEquals(List.of(30L, 50L, 20L), tradeQuantities(result));
        assertTrue(h.engine.snapshot().asks().isEmpty()); assertEquals(50, h.engine.snapshot().bids().getFirst().totalQuantity());
        assertEquals(102, h.engine.snapshot().bids().getFirst().priceTicks());
        assertEquals(100, h.buyer.order("N4").cumQty()); assertEquals(50, h.buyer.order("N4").leavesQty());
    }

    @Test void crossingMultiplePricesPlansEachLevelSeparatelyBeforeMovingToNextPrice() {
        var h = three(new ProRataAllocationPolicy()); h.apply(n(4, SELL, 102, 200)); h.apply(n(5, SELL, 102, 100));
        var result = h.apply(n(6, BUY, 102, 120));
        assertEquals(List.of(30L, 50L, 20L, 14L, 6L), tradeQuantities(result));
        assertEquals(List.of(101L, 101L, 101L, 102L, 102L), result.trades().stream().map(Trade::priceTicks).toList());
        assertEquals(List.of(1L, 2L, 3L, 4L, 5L), result.trades().stream().map(Trade::restingOrderId).toList());
        assertEquals(280, h.engine.snapshot().asks().getFirst().totalQuantity());
        assertEquals(120, h.buyer.order("N6").cumQty());
    }

    @Test void sellAggressorUsesBestBidThenSameProportionalRule() {
        var h = new Harness(new ProRataAllocationPolicy());
        h.apply(n(1, BUY, 100, 200)); h.apply(n(2, BUY, 101, 30)); h.apply(n(3, BUY, 101, 50)); h.apply(n(4, BUY, 101, 20));
        var result = h.apply(n(5, SELL, 100, 37));
        assertEquals(List.of(12L, 18L, 7L), tradeQuantities(result));
        assertTrue(result.trades().stream().allMatch(t -> t.priceTicks() == 101));
        assertEquals(0, h.buyer.order("N1").cumQty());
    }

    @Test void zeroAllocationsProduceNoZeroTradeOrExecutionEvent() {
        var h = new Harness(new ProRataAllocationPolicy());
        h.apply(n(1, SELL, 101, 1)); h.apply(n(2, SELL, 101, 1)); h.apply(n(3, SELL, 101, 1));
        var result = h.apply(n(4, BUY, 101, 1));
        assertEquals(List.of(new Trade(1, 1, 4, BUY, 1, 101)), result.trades());
        assertEquals(1, result.events().stream().filter(MatchingEvent.Traded.class::isInstance).count());
        assertEquals(0, h.seller.order("N2").cumQty()); assertEquals(0, h.seller.order("N3").cumQty());
    }

    @Test void cancelAndReductionBeforeAllocationUseUpdatedLevelSizes() {
        var h = three(new ProRataAllocationPolicy()); h.apply(new MatchingCommand.CancelOrder("C2", 2, "S"));
        h.apply(new MatchingCommand.ReplaceOrder("R1", 1, "S", 101, 10));
        var result = h.apply(n(4, BUY, 101, 9)); assertEquals(List.of(3L, 6L), tradeQuantities(result));
        assertEquals(21, h.engine.snapshot().asks().getFirst().totalQuantity());
        assertEquals(OwnOrder.Status.CANCELED, h.seller.order("N2").status());
    }

    @Test void increaseLosesFifoResidualPriorityAndRepricingUpdatesPriceChoice() {
        var h = new Harness(new ProRataAllocationPolicy()); h.apply(n(1, SELL, 101, 1)); h.apply(n(2, SELL, 101, 1));
        h.apply(new MatchingCommand.ReplaceOrder("R1", 1, "S", 101, 2));
        assertEquals(2, h.apply(n(3, BUY, 101, 1)).trades().getFirst().restingOrderId());
        h.apply(n(4, SELL, 102, 50)); h.apply(new MatchingCommand.ReplaceOrder("R4", 4, "S", 100, 50));
        assertEquals(4, h.apply(n(5, BUY, 101, 1)).trades().getFirst().restingOrderId());
    }

    @Test void multiplePartialFillsKeepTrackerAccountingAndDuplicateResultsAreHarmless() {
        var h = three(new ProRataAllocationPolicy()); h.apply(n(4, BUY, 101, 37));
        var second = h.apply(n(5, BUY, 101, 13)); assertEquals(List.of(4L, 7L, 2L), tradeQuantities(second));
        assertEquals(16, h.seller.order("N1").cumQty()); assertEquals(25, h.seller.order("N2").cumQty());
        assertEquals(9, h.seller.order("N3").cumQty());
        for (long id = 1; id <= 3; id++) assertEquals(OwnOrder.Status.PARTIALLY_FILLED, h.seller.order("N" + id).status());
        var before = h.seller.journal(); assertFalse(h.seller.onResult(second)); assertFalse(h.buyer.onResult(second)); assertFalse(h.md.onResult(second));
        assertEquals(before, h.seller.journal()); assertEquals(h.seller.view(), ExecutionJournal.replay(before).view()); h.check();
    }

    private static Harness overflowSetup() {
        var h = new Harness(new ProRataAllocationPolicy()); h.apply(n(1, SELL, 100, 1));
        h.apply(n(2, SELL, 101, 4_000_000_000L)); h.apply(n(3, SELL, 101, 4_000_000_000L)); return h;
    }
    @Test void overflowAtSecondLevelRollsBackEarlierFillsNewIdsCountersAndOutbox() {
        var h = overflowSetup(); var before = h.engine.snapshot(); var own = h.seller.journal(); var pending = h.engine.pendingResults();
        assertThrows(ArithmeticException.class, () -> h.engine.submit(n(4, BUY, 101, 4_000_000_000L)));
        assertEquals(before, h.engine.snapshot()); assertEquals(pending, h.engine.pendingResults()); assertEquals(own, h.seller.journal()); h.check();
        var retry = h.apply(n(4, BUY, 101, 2)); assertEquals(4, retry.batchId());
        assertEquals(List.of(1L, 2L), retry.trades().stream().map(Trade::tradeId).toList());
        assertEquals(7, retry.events().getFirst().eventId());
    }

    @Test void overflowDuringCrossingReplaceRestoresOriginalOrderAndRequestCanBeCorrected() {
        var h = overflowSetup(); h.apply(n(4, BUY, 99, 4_000_000_000L)); var before = h.engine.snapshot();
        assertThrows(ArithmeticException.class, () -> h.engine.replace(new MatchingCommand.ReplaceOrder("R4", 4, "B", 101, 4_000_000_000L)));
        assertEquals(before, h.engine.snapshot()); assertEquals("N4", h.buyer.order("N4").acceptedClOrdId()); h.check();
        var fixed = h.apply(new MatchingCommand.ReplaceOrder("R4", 4, "B", 101, 2));
        assertEquals(2, fixed.order().cumQuantity()); assertEquals(OwnOrder.Status.FILLED, h.buyer.order("N4").status());
    }

    @Test void invalidPlansAreRejectedBeforeBookMutationAndCannotHangOrOverfill() {
        List<AllocationPolicy> policies = List.of(
                (l, q) -> null,
                (l, q) -> new AllocationResult(List.of()),
                (l, q) -> plan(1, 0, 2, 0, 3, 0), // underallocation
                (l, q) -> plan(1, 2, 2, 0, 3, 0), // over match=1
                (l, q) -> plan(1, 31, 2, 0, 3, 0), // over source cap
                (l, q) -> plan(99, 1, 2, 0, 3, 0), // unknown ID
                (l, q) -> plan(2, 1, 1, 0, 3, 0), // wrong order
                (l, q) -> plan(1, 1, 1, 0, 3, 0)); // duplicate ID
        for (var policy : policies) {
            var h = three(policy); var before = h.engine.snapshot();
            assertThrows(RuntimeException.class, () -> h.engine.submit(n(4, BUY, 101, 1)));
            assertEquals(before, h.engine.snapshot()); assertTrue(h.engine.pendingResults().isEmpty()); h.check();
        }
        assertThrows(NullPointerException.class, () -> new MatchingEngine("TEST", (AllocationPolicy) null));
    }
    private static AllocationResult plan(long... values) {
        var list = new ArrayList<AllocationResult.Allocation>();
        for (int i = 0; i < values.length; i += 2) list.add(new AllocationResult.Allocation(values[i], values[i + 1]));
        return new AllocationResult(list);
    }

    @Test void policyCallbackCannotReenterMutationOrPublication() {
        var engine = new MatchingEngine[1];
        engine[0] = new MatchingEngine("TEST", (level, qty) -> {
            assertThrows(IllegalStateException.class, () -> engine[0].submit(n(99, BUY, 99, 1)));
            assertThrows(IllegalStateException.class, () -> engine[0].publishNext(ignored -> { }));
            return new FifoAllocationPolicy().allocate(level, qty);
        });
        engine[0].submit(n(1, SELL, 101, 30)); engine[0].submit(n(2, BUY, 101, 1));
        assertEquals(29, engine[0].snapshot().asks().getFirst().totalQuantity()); engine[0].assertInvariants();
    }

    @Test void same1204CommandStreamReplaysExactlyForEachPolicyWithIndependentL3L2AndJournals() {
        var commands = new ArrayList<MatchingCommand>();
        for (int cycle = 0; cycle < 100; cycle++) {
            long id = cycle * 10L;
            commands.add(n(id + 1, SELL, 101, 30)); commands.add(n(id + 2, SELL, 101, 50));
            commands.add(n(id + 3, SELL, 101, 20)); commands.add(n(id + 4, SELL, 102, 200));
            commands.add(n(id + 5, BUY, 101, 37)); commands.add(n(id + 6, BUY, 101, 10));
            commands.add(new MatchingCommand.CancelOrder("C3-" + id, id + 3, "S"));
            commands.add(new MatchingCommand.ReplaceOrder("R2-" + id, id + 2, "S", 101, 80));
            commands.add(new MatchingCommand.ReplaceOrder("R4-" + id, id + 4, "S", 102, 180));
            commands.add(n(id + 7, BUY, 102, 50)); commands.add(n(id + 8, BUY, 102, 300));
            commands.add(new MatchingCommand.CancelOrder("C8-" + id, id + 8, "B"));
        }
        commands.add(n(2001, SELL, 101, 30)); commands.add(n(2002, SELL, 101, 50));
        commands.add(n(2003, SELL, 101, 20)); commands.add(n(2004, BUY, 101, 17)); assertEquals(1204, commands.size());
        var fifo = replay(commands, new FifoAllocationPolicy()); var pro = replay(commands, new ProRataAllocationPolicy());
        for (var first : List.of(fifo, pro)) {
            var second = replay(commands, first == fifo ? new FifoAllocationPolicy() : new ProRataAllocationPolicy());
            assertEquals(first.results, second.results); assertEquals(first.engine.snapshot(), second.engine.snapshot());
            assertEquals(first.md.snapshot(), second.md.snapshot()); assertEquals(first.md.l2(), second.md.l2());
            assertEquals(first.buyer.journal(), second.buyer.journal()); assertEquals(first.seller.journal(), second.seller.journal());
            assertEquals(first.buyer.view(), ExecutionJournal.replay(first.buyer.journal()).view());
            assertEquals(first.seller.view(), ExecutionJournal.replay(first.seller.journal()).view());
        }
        assertNotEquals(fifo.md.snapshot(), pro.md.snapshot()); assertEquals(fifo.md.l2(), pro.md.l2());
    }
    private static Harness replay(List<MatchingCommand> commands, AllocationPolicy policy) {
        var h = new Harness(policy); for (var command : commands) h.apply(command); return h;
    }
}
