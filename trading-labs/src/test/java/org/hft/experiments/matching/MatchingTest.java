package org.hft.experiments.matching;

import org.hft.experiments.fix.ExecutionJournal;
import org.hft.experiments.fix.OwnOrder;
import org.hft.experiments.matching.adapters.MarketDataOutputAdapter;
import org.hft.experiments.matching.adapters.OwnOrderOutputAdapter;
import org.hft.experiments.orderbook.BookEvent;
import org.hft.experiments.orderbook.L2Projection;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.hft.experiments.matching.MatchingOrder.Side.*;
import static org.junit.jupiter.api.Assertions.*;

class MatchingTest {
    static MatchingCommand.NewOrder n(long id, MatchingOrder.Side side, long price, long qty) {
        return new MatchingCommand.NewOrder("N" + id, id, side == BUY ? "B" : "S", side, price, qty);
    }
    static final class Harness {
        final MatchingEngine engine = new MatchingEngine("TEST");
        final MarketDataOutputAdapter md = new MarketDataOutputAdapter("TEST");
        final OwnOrderOutputAdapter buyer = new OwnOrderOutputAdapter("B", "TEST"), seller = new OwnOrderOutputAdapter("S", "TEST");
        final List<MatchResult> results = new ArrayList<>();
        MatchResult apply(MatchingCommand command) {
            var result = engine.apply(command); results.add(result);
            assertTrue(engine.publishNext(batch -> { md.onResult(batch); buyer.onResult(batch); seller.onResult(batch); }));
            check(); return result;
        }
        MatchResult replace(long id, MatchingOrder.Side side, String request, long price, long total) {
            return apply(new MatchingCommand.ReplaceOrder(request, id, side == BUY ? "B" : "S", price, total));
        }
        void check() {
            engine.assertInvariants();
            var expected = MarketDataOutputAdapter.project(engine.snapshot());
            assertEquals(expected, md.snapshot()); assertEquals(new L2Projection(expected).snapshot(), md.l2());
        }
    }
    private static List<Long> ids(MatchingEngineSnapshot.Level level) { return level.orders().stream().map(MatchingOrder::orderId).toList(); }

    @Test void requiredBuy120ProducesThreeTrades30_70_20AtRestingPrices() {
        var h = new Harness(); h.apply(n(1, SELL, 101, 30)); h.apply(n(2, SELL, 101, 70)); h.apply(n(3, SELL, 102, 40));
        var result = h.apply(n(4, BUY, 102, 120));
        assertEquals(List.of(new Trade(1, 1, 4, BUY, 30, 101), new Trade(2, 2, 4, BUY, 70, 101), new Trade(3, 3, 4, BUY, 20, 102)), result.trades());
        assertEquals(120, result.order().cumQuantity()); assertEquals(0, result.order().remainingQuantity());
        assertTrue(h.engine.snapshot().bids().isEmpty());
        assertEquals(List.of(3L), ids(h.engine.snapshot().asks().getFirst()));
        assertEquals(20, h.engine.snapshot().asks().getFirst().totalQuantity());
        assertEquals(OwnOrder.Status.FILLED, h.buyer.order("N4").status());
        assertEquals(120, h.buyer.order("N4").cumQty());
        assertEquals(30, h.seller.order("N1").cumQty()); assertEquals(70, h.seller.order("N2").cumQty());
        assertEquals(20, h.seller.order("N3").cumQty()); assertEquals(20, h.seller.order("N3").leavesQty());
        assertEquals(List.of(new BookEvent.Execute(1, 30), new BookEvent.Execute(2, 70), new BookEvent.Execute(3, 20)), h.md.events(result));
    }

    @Test void nonCrossingNewRestsAndFilledAggressorCannotTradeAgain() {
        var h = new Harness(); assertTrue(h.apply(n(1, BUY, 100, 10)).trades().isEmpty());
        h.apply(n(2, SELL, 100, 10));
        var later = h.apply(n(3, SELL, 99, 5));
        assertTrue(later.trades().isEmpty()); assertTrue(h.engine.snapshot().bids().isEmpty());
        assertEquals(10, h.buyer.order("N1").cumQty());
    }

    @Test void excessiveBuyRemainderRestsAtItsOwnLimit() {
        var h = new Harness(); h.apply(n(1, SELL, 101, 10));
        var result = h.apply(n(2, BUY, 103, 25));
        assertEquals(10, result.trades().getFirst().quantity()); assertEquals(101, result.trades().getFirst().priceTicks());
        assertEquals(15, result.order().remainingQuantity());
        assertEquals(103, h.engine.snapshot().bids().getFirst().priceTicks());
        assertEquals(List.of(new BookEvent.Execute(1, 10), new BookEvent.Add(2, org.hft.experiments.orderbook.Side.BUY, 103, 15)), h.md.events(result));
    }

    @Test void sellSweepsBestBidsAndRestsResidualAtSellLimit() {
        var h = new Harness(); h.apply(n(1, BUY, 102, 30)); h.apply(n(2, BUY, 101, 20));
        var result = h.apply(n(3, SELL, 100, 70));
        assertEquals(List.of(new Trade(1, 1, 3, SELL, 30, 102), new Trade(2, 2, 3, SELL, 20, 101)), result.trades());
        assertEquals(20, result.order().remainingQuantity()); assertEquals(100, h.engine.snapshot().asks().getFirst().priceTicks());
        assertEquals(50, h.seller.order("N3").cumQty());
    }

    @Test void betterPriceOutranksOlderTimeInBothDirections() {
        var h = new Harness(); h.apply(n(1, SELL, 102, 10)); h.apply(n(2, SELL, 101, 10));
        assertEquals(List.of(2L, 1L), h.apply(n(3, BUY, 102, 15)).trades().stream().map(Trade::restingOrderId).toList());
        var reverse = new Harness(); reverse.apply(n(1, BUY, 100, 10)); reverse.apply(n(2, BUY, 101, 10));
        assertEquals(List.of(2L, 1L), reverse.apply(n(3, SELL, 100, 15)).trades().stream().map(Trade::restingOrderId).toList());
    }

    @Test void partialFillKeepsFifoAndOrderPriority() {
        var h = new Harness(); var first = h.apply(n(1, SELL, 101, 30)).order(); h.apply(n(2, SELL, 101, 70));
        h.apply(n(3, BUY, 101, 10));
        assertEquals(List.of(1L, 2L), ids(h.engine.snapshot().asks().getFirst()));
        assertEquals(first.priority(), h.engine.snapshot().asks().getFirst().orders().getFirst().priority());
        var next = h.apply(n(4, BUY, 101, 25));
        assertEquals(List.of(1L, 2L), next.trades().stream().map(Trade::restingOrderId).toList());
        assertEquals(List.of(20L, 5L), next.trades().stream().map(Trade::quantity).toList());
    }

    @Test void cancelHeadMiddleTailByIdAndRemoveEmptyLevels() {
        for (long target : List.of(1L, 2L, 3L)) {
            var h = new Harness(); for (long id = 1; id <= 3; id++) h.apply(n(id, SELL, 101, 10));
            h.apply(new MatchingCommand.CancelOrder("C" + target, target, "S"));
            assertEquals(List.of(1L, 2L, 3L).stream().filter(id -> id != target).toList(), ids(h.engine.snapshot().asks().getFirst()));
            assertEquals(OwnOrder.Status.CANCELED, h.seller.order("N" + target).status());
            for (long id : List.of(1L, 2L, 3L)) if (id != target) h.apply(new MatchingCommand.CancelOrder("C" + id, id, "S"));
            assertTrue(h.engine.snapshot().asks().isEmpty());
        }
    }

    @Test void quantityReductionPreservesPriorityAndUsesPublicPartialCancel() {
        var h = new Harness(); var initial = h.apply(n(1, SELL, 101, 30)).order(); h.apply(n(2, SELL, 101, 70));
        var result = h.replace(1, SELL, "R1", 101, 20);
        assertEquals(initial.priority(), result.order().priority()); assertEquals(List.of(1L, 2L), ids(h.engine.snapshot().asks().getFirst()));
        assertEquals(List.of(new BookEvent.CancelPartial(1, 10)), h.md.events(result));
        assertEquals("R1", h.seller.order("N1").acceptedClOrdId());
        assertEquals(List.of(20L, 5L), h.apply(n(3, BUY, 101, 25)).trades().stream().map(Trade::quantity).toList());
    }

    @Test void increasingQuantityLosesPriorityEvenWithSamePriceAndSameMatchingId() {
        var h = new Harness(); var original = h.apply(n(1, SELL, 101, 30)).order(); h.apply(n(2, SELL, 101, 70));
        var result = h.replace(1, SELL, "R1", 101, 40);
        assertTrue(result.order().priority() > original.priority()); assertEquals(List.of(2L, 1L), ids(h.engine.snapshot().asks().getFirst()));
        assertEquals(List.of(new BookEvent.Delete(1), new BookEvent.Add(1, org.hft.experiments.orderbook.Side.SELL, 101, 40)), h.md.events(result));
        assertEquals(List.of(2L, 1L), h.apply(n(3, BUY, 101, 80)).trades().stream().map(Trade::restingOrderId).toList());
    }

    @Test void priceChangeLosesPriorityAtTargetLevel() {
        var h = new Harness(); h.apply(n(1, SELL, 102, 30)); h.apply(n(2, SELL, 101, 40));
        h.replace(1, SELL, "R1", 101, 30);
        assertEquals(List.of(2L, 1L), ids(h.engine.snapshot().asks().getFirst()));
    }

    @Test void crossingReplacementMatchesImmediatelyAfterPreservingKnownCumQty() {
        var h = new Harness(); h.apply(n(1, SELL, 105, 100)); h.apply(n(2, BUY, 105, 40));
        h.apply(n(3, BUY, 100, 30));
        var replaced = h.replace(1, SELL, "R1", 99, 120);
        assertEquals(List.of(new Trade(2, 3, 1, SELL, 30, 100)), replaced.trades());
        assertEquals(70, replaced.order().cumQuantity()); assertEquals(50, replaced.order().remainingQuantity());
        assertEquals(70, h.seller.order("N1").cumQty()); assertEquals(50, h.seller.order("N1").leavesQty());
        assertEquals(99, h.engine.snapshot().asks().getFirst().priceTicks());
    }

    @Test void noOpReplacementPreservesPriorityAndDoesNotEmitPublicMutation() {
        var h = new Harness(); var first = h.apply(n(1, SELL, 101, 30)).order(); var publicBefore = h.md.snapshot();
        var result = h.replace(1, SELL, "R1", 101, 30);
        assertEquals(first.priority(), result.order().priority()); assertTrue(h.md.events(result).isEmpty());
        assertEquals(publicBefore, h.md.snapshot()); assertEquals("R1", h.seller.order("N1").acceptedClOrdId());
    }

    @Test void duplicateIdsRequestReuseAndUnauthorizedCommandsNeverChangeBookOrOutputs() {
        var h = new Harness(); h.apply(n(1, SELL, 101, 30));
        var before = h.engine.snapshot(); var pending = h.engine.pendingResults();
        for (var command : List.of(n(1, SELL, 102, 40), new MatchingCommand.NewOrder("N1", 2, "S", SELL, 102, 10),
                new MatchingCommand.CancelOrder("C1", 1, "B"), new MatchingCommand.ReplaceOrder("R1", 1, "B", 99, 40),
                new MatchingCommand.CancelOrder("UNKNOWN", 999, "S"))) {
            assertThrows(RuntimeException.class, () -> h.engine.apply(command));
            assertEquals(before, h.engine.snapshot()); assertEquals(pending, h.engine.pendingResults());
        }
        h.apply(new MatchingCommand.CancelOrder("C1", 1, "S"));
        assertThrows(IllegalArgumentException.class, () -> h.engine.submit(n(1, SELL, 101, 30))); // Epoch-wide identity.
        h.check();
    }

    @Test void replacementTotalMustExceedCumAndRejectedRequestCanBeCorrectedWithoutIdConsumption() {
        var h = new Harness(); h.apply(n(1, SELL, 101, 30)); h.apply(n(2, BUY, 101, 20));
        var before = h.engine.snapshot();
        assertThrows(IllegalArgumentException.class, () -> h.engine.replace(new MatchingCommand.ReplaceOrder("R1", 1, "S", 101, 20)));
        assertEquals(before, h.engine.snapshot());
        h.replace(1, SELL, "R1", 101, 25);
        assertEquals(20, h.seller.order("N1").cumQty()); assertEquals(5, h.seller.order("N1").leavesQty());
    }

    @Test void invalidLocalValuesAndAggregateOverflowAreAtomic() {
        var engine = new MatchingEngine("TEST"); engine.submit(n(1, BUY, 100, Long.MAX_VALUE));
        var before = engine.snapshot(); var pending = engine.pendingResults();
        assertThrows(ArithmeticException.class, () -> engine.submit(n(2, BUY, 100, 1)));
        assertThrows(IllegalArgumentException.class, () -> n(0, BUY, 100, 1));
        assertThrows(IllegalArgumentException.class, () -> n(2, BUY, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> n(2, BUY, 100, 0));
        assertThrows(NullPointerException.class, () -> new MatchingCommand.NewOrder("N2", 2, "B", null, 100, 1));
        assertThrows(NullPointerException.class, () -> engine.apply(null));
        assertEquals(before, engine.snapshot()); assertEquals(pending, engine.pendingResults());
        var next = engine.submit(n(2, BUY, 99, 1)); assertEquals(2, next.batchId());
        engine.assertInvariants();
    }

    @Test void sameParticipantBothSidesReceiveBothFillsWithoutSelfTradePrevention() {
        var engine = new MatchingEngine("TEST"); var own = new OwnOrderOutputAdapter("P", "TEST");
        own.onResult(engine.submit(new MatchingCommand.NewOrder("N1", 1, "P", SELL, 100, 10)));
        own.onResult(engine.submit(new MatchingCommand.NewOrder("N2", 2, "P", BUY, 100, 10)));
        assertEquals(10, own.order("N1").cumQty()); assertEquals(10, own.order("N2").cumQty());
        assertEquals(OwnOrder.Status.FILLED, own.order("N1").status()); assertEquals(OwnOrder.Status.FILLED, own.order("N2").status());
        assertEquals(own.view(), ExecutionJournal.replay(own.journal()).view());
    }

    @Test void snapshotsAndResultsAreDetachedImmutable() {
        var h = new Harness(); var result = h.apply(n(1, SELL, 101, 30)); var before = h.engine.snapshot();
        h.apply(n(2, BUY, 101, 10));
        assertEquals(30, before.asks().getFirst().orders().getFirst().remainingQuantity());
        assertEquals(30, result.order().remainingQuantity());
        assertThrows(UnsupportedOperationException.class, () -> before.asks().clear());
        assertThrows(UnsupportedOperationException.class, () -> before.asks().getFirst().orders().clear());
        assertThrows(UnsupportedOperationException.class, () -> result.events().clear());
    }

    @Test void boundedOutboxRejectsNewMutationUntilPublishedWithoutConsumingIds() {
        var engine = new MatchingEngine("TEST", 1); var md = new MarketDataOutputAdapter("TEST");
        engine.submit(n(1, SELL, 101, 30)); var before = engine.snapshot();
        assertThrows(IllegalStateException.class, () -> engine.submit(n(2, BUY, 101, 10)));
        assertEquals(before, engine.snapshot()); engine.publishNext(md::onResult);
        var next = engine.submit(n(2, BUY, 101, 10)); assertEquals(2, next.batchId()); assertEquals(1, next.trades().getFirst().tradeId());
        engine.publishNext(md::onResult); assertEquals(MarketDataOutputAdapter.project(engine.snapshot()), md.snapshot());
    }

    @Test void downstreamFailureRetainsCommittedBatchAndRetryDoesNotDoubleApply() {
        var engine = new MatchingEngine("TEST"); var md = new MarketDataOutputAdapter("TEST");
        var own = new OwnOrderOutputAdapter("S", "TEST"); var result = engine.submit(n(1, SELL, 101, 30));
        assertThrows(IllegalStateException.class, () -> engine.publishNext(batch -> { md.onResult(batch); throw new IllegalStateException("second subscriber unavailable"); }));
        assertTrue(engine.publicationFailed()); assertEquals(List.of(result), engine.pendingResults());
        assertEquals(MarketDataOutputAdapter.project(engine.snapshot()), md.snapshot());
        assertThrows(IllegalStateException.class, () -> engine.submit(n(2, BUY, 101, 10)));
        assertTrue(engine.publishNext(batch -> { assertFalse(md.onResult(batch)); own.onResult(batch); }));
        assertFalse(engine.publicationFailed()); assertTrue(engine.pendingResults().isEmpty());
        assertEquals(30, own.order("N1").leavesQty());
        assertFalse(engine.publishNext(md::onResult));
    }

    @Test void retryAfterOneParticipantReceivedFillDoesNotDuplicateExecutionAccounting() {
        var h = new Harness(); h.apply(n(1, SELL, 101, 30));
        var trade = h.engine.submit(n(2, BUY, 101, 10));
        assertThrows(IllegalStateException.class, () -> h.engine.publishNext(batch -> {
            h.md.onResult(batch); h.seller.onResult(batch);
            throw new IllegalStateException("buyer unavailable");
        }));
        assertEquals(10, h.seller.order("N1").cumQty());
        var journal = h.seller.journal();
        h.engine.publishNext(batch -> {
            assertEquals(trade, batch); assertFalse(h.md.onResult(batch)); assertFalse(h.seller.onResult(batch));
            assertTrue(h.buyer.onResult(batch));
        });
        assertEquals(journal, h.seller.journal()); assertEquals(10, h.buyer.order("N2").cumQty());
        assertEquals(20, h.seller.order("N1").leavesQty()); h.check();
    }

    @Test void publicationCallbackCannotReenterMutation() {
        var engine = new MatchingEngine("TEST"); engine.submit(n(1, BUY, 100, 10));
        var blocked = new AtomicBoolean();
        engine.publishNext(batch -> {
            assertThrows(IllegalStateException.class, () -> engine.submit(n(2, SELL, 100, 10)));
            assertThrows(IllegalStateException.class, () -> engine.publishNext(ignored -> { })); blocked.set(true);
        });
        assertTrue(blocked.get()); assertEquals(10, engine.snapshot().bids().getFirst().totalQuantity());
    }

    @Test void adaptersRejectGapsConflictsAndLastEventFailureWithoutPartialCommit() {
        var engine = new MatchingEngine("TEST"); var first = engine.submit(n(1, SELL, 101, 30));
        var second = engine.submit(n(2, BUY, 101, 10));
        var md = new MarketDataOutputAdapter("TEST"); var own = new OwnOrderOutputAdapter("B", "TEST");
        assertThrows(IllegalArgumentException.class, () -> md.onResult(second));
        assertThrows(IllegalArgumentException.class, () -> own.onResult(second));
        md.onResult(first); own.onResult(first); var oldL3 = md.snapshot(); var oldOwn = own.view();
        var events = new ArrayList<>(second.events());
        var traded = (MatchingEvent.Traded) events.getLast();
        var wrong = new MatchingOrder(999, "S", "N999", "N999", SELL, 101, 10, 10, 0, 99);
        events.set(events.size() - 1, new MatchingEvent.Traded(traded.eventId(), new Trade(1, 999, 2, BUY, 10, 101), wrong, traded.aggressorAfter()));
        var corrupt = new MatchResult(second.batchId(), second.symbol(), second.command(), second.order(), events);
        assertThrows(NoSuchElementException.class, () -> md.onResult(corrupt));
        assertEquals(oldL3, md.snapshot());
        // Participant B ignores S, so corrupt the final aggressor cumulative state too.
        var badAggressor = new MatchingOrder(2, "B", "N2", "N2", BUY, 101, 10, 5, 5, 2);
        events.set(events.size() - 1, new MatchingEvent.Traded(traded.eventId(), traded.trade(), traded.restingAfter(), badAggressor));
        var badOwn = new MatchResult(second.batchId(), second.symbol(), second.command(), second.order(), events);
        assertThrows(IllegalArgumentException.class, () -> own.onResult(badOwn)); assertEquals(oldOwn, own.view());
        md.onResult(second); own.onResult(second);
        assertThrows(IllegalArgumentException.class, () -> md.onResult(corrupt));
        assertFalse(own.onResult(second));
    }
}
