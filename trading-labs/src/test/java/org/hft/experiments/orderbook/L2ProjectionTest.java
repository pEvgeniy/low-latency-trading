package org.hft.experiments.orderbook;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

class L2ProjectionTest {
    // B1/B2/B3 = 1/2/3, A1/A2/A3 = 4/5/6. BID = BUY, ASK = SELL.
    private static final List<BookEvent> SCENARIO = List.of(
            new BookEvent.Add(1, Side.BUY, 100, 60),
            new BookEvent.Add(2, Side.BUY, 100, 40),
            new BookEvent.Add(3, Side.BUY, 99, 20),
            new BookEvent.Add(4, Side.SELL, 101, 30),
            new BookEvent.Add(5, Side.SELL, 101, 70),
            new BookEvent.Add(6, Side.SELL, 102, 40),
            new BookEvent.Execute(4, 30),
            new BookEvent.Execute(5, 20),
            new BookEvent.CancelPartial(1, 10),
            new BookEvent.Delete(3));

    private static L2Projection project(OrderBook book) {
        return new L2Projection(book.snapshot(Integer.MAX_VALUE));
    }

    @Test void deterministicScenarioHasExactL2L3AndQueueQuantities() {
        var book = new OrderBook();
        SCENARIO.forEach(book::apply);
        var projection = project(book);
        assertEquals(new L2Projection.Snapshot(List.of(new L2Projection.Level(100, 90, 2)),
                List.of(new L2Projection.Level(101, 50, 1), new L2Projection.Level(102, 40, 1))),
                projection.snapshot());
        assertEquals(OptionalLong.of(100), projection.snapshot().bestBid());
        assertEquals(OptionalLong.of(101), projection.snapshot().bestAsk());
        assertEquals(OptionalLong.of(1), projection.snapshot().spreadTicks());
        assertEquals(List.of(new Order(1, Side.BUY, 100, 50), new Order(2, Side.BUY, 100, 40)),
                book.orders(Side.BUY, 100));
        assertEquals(List.of(new Order(5, Side.SELL, 101, 50)), book.orders(Side.SELL, 101));
        assertEquals(List.of(new Order(6, Side.SELL, 102, 40)), book.orders(Side.SELL, 102));
        assertEquals(OptionalLong.of(50), projection.quantityAhead(2));
        assertEquals(OptionalLong.of(0), projection.quantityAhead(5));
        assertEquals(OptionalLong.empty(), projection.quantityAhead(4));
        assertEquals(OptionalLong.empty(), projection.quantityAhead(-1));
    }

    @Test void everyStepMatchesIndependentIncrementalLevelDeltasAndL3Totals() {
        var book = new OrderBook();
        var bids = new TreeMap<Long, L2Projection.Level>(java.util.Comparator.reverseOrder());
        var asks = new TreeMap<Long, L2Projection.Level>();
        // Independently specified level deltas, not calculated from projection or book aggregates.
        long[][] deltas = {{100, 60, 1}, {100, 40, 1}, {99, 20, 1}, {101, 30, 1},
                {101, 70, 1}, {102, 40, 1}, {101, -30, -1}, {101, -20, 0},
                {100, -10, 0}, {99, -20, -1}};
        for (int i = 0; i < SCENARIO.size(); i++) {
            book.apply(SCENARIO.get(i));
            long[] delta = deltas[i];
            Map<Long, L2Projection.Level> side = delta[0] <= 100 ? bids : asks;
            var old = side.getOrDefault(delta[0], new L2Projection.Level(delta[0], 0, 0));
            var next = new L2Projection.Level(delta[0], old.totalQuantity() + delta[1],
                    old.orderCount() + (int) delta[2]);
            if (next.orderCount() == 0) side.remove(delta[0]);
            else side.put(delta[0], next);
            var expected = new L2Projection.Snapshot(List.copyOf(bids.values()), List.copyOf(asks.values()));
            assertEquals(expected, project(book).snapshot(), "sequence " + (i + 1));
            var l3 = book.snapshot(Integer.MAX_VALUE);
            for (var levels : List.of(l3.bids(), l3.asks())) {
                for (var level : levels) {
                    assertEquals(level.totalQuantity(), level.orders().stream()
                            .mapToLong(Order::remainingQuantity).sum());
                }
            }
        }
    }

    @Test void betterPricesComeFirstRegardlessOfArrivalAndAheadIsLocalToLevel() {
        var book = new OrderBook();
        book.apply(new BookEvent.Add(1, Side.BUY, 99, 10));
        book.apply(new BookEvent.Add(2, Side.BUY, 100, 20));
        book.apply(new BookEvent.Add(3, Side.SELL, 103, 30));
        book.apply(new BookEvent.Add(4, Side.SELL, 101, 40));
        var projection = project(book);
        assertEquals(List.of(100L, 99L), projection.snapshot().bids().stream()
                .map(L2Projection.Level::priceTicks).toList());
        assertEquals(List.of(101L, 103L), projection.snapshot().asks().stream()
                .map(L2Projection.Level::priceTicks).toList());
        assertEquals(OptionalLong.of(0), projection.quantityAhead(1));
        assertEquals(OptionalLong.of(0), projection.quantityAhead(3));
    }

    @Test void partialChangesPreserveFifoAndReplaceMovesToTail() {
        var book = new OrderBook();
        book.apply(new BookEvent.Add(1, Side.BUY, 100, 60));
        book.apply(new BookEvent.Add(2, Side.BUY, 100, 40));
        book.apply(new BookEvent.Add(3, Side.BUY, 100, 20));
        book.apply(new BookEvent.Execute(2, 5)); // Execution targets the specified ID, even behind head.
        book.apply(new BookEvent.CancelPartial(1, 10));
        assertEquals(List.of(1L, 2L, 3L), book.orders(Side.BUY, 100).stream().map(Order::orderId).toList());
        assertEquals(OptionalLong.of(50), project(book).quantityAhead(2));
        assertEquals(OptionalLong.of(85), project(book).quantityAhead(3));
        book.apply(new BookEvent.Replace(1, 4, 100, 25));
        assertEquals(List.of(2L, 3L, 4L), book.orders(Side.BUY, 100).stream().map(Order::orderId).toList());
        assertEquals(OptionalLong.of(55), project(book).quantityAhead(4));
        assertEquals(OptionalLong.empty(), project(book).quantityAhead(1));
    }

    @Test void lastOrderRemovalDropsLevelAndUpdatesBestPrices() {
        var book = new OrderBook();
        book.apply(new BookEvent.Add(1, Side.BUY, 100, 10));
        book.apply(new BookEvent.Add(2, Side.BUY, 99, 20));
        book.apply(new BookEvent.Add(3, Side.SELL, 101, 30));
        book.apply(new BookEvent.Execute(1, 10));
        assertEquals(OptionalLong.of(99), project(book).snapshot().bestBid());
        assertEquals(1, project(book).snapshot().bids().size());
        book.apply(new BookEvent.Delete(3));
        assertTrue(project(book).snapshot().asks().isEmpty());
        assertEquals(OptionalLong.empty(), project(book).snapshot().bestAsk());
        assertEquals(OptionalLong.empty(), project(book).snapshot().spreadTicks());
    }

    @Test void invalidEventsLeaveProjectionAndQueueUnchanged() {
        var book = new OrderBook();
        SCENARIO.forEach(book::apply);
        var before = project(book);
        for (var invalid : List.of(new BookEvent.Add(2, Side.SELL, 101, 1),
                new BookEvent.Execute(1, 51), new BookEvent.CancelPartial(2, 40),
                new BookEvent.Delete(99), new BookEvent.Replace(1, 2, 100, 1),
                new BookEvent.Replace(1, 7, 100, Long.MAX_VALUE))) {
            assertThrows(RuntimeException.class, () -> book.apply(invalid));
            assertEquals(before.snapshot(), project(book).snapshot());
            assertEquals(before.quantityAhead(2), project(book).quantityAhead(2));
        }
    }

    @Test void emptyOneSidedLockedCrossedAndExtremePricesHaveExplicitSpread() {
        var book = new OrderBook();
        assertEquals(OptionalLong.empty(), project(book).snapshot().bestBid());
        assertEquals(OptionalLong.empty(), project(book).snapshot().spreadTicks());
        book.apply(new BookEvent.Add(1, Side.BUY, Long.MAX_VALUE, Long.MAX_VALUE));
        assertEquals(OptionalLong.empty(), project(book).snapshot().spreadTicks());
        book.apply(new BookEvent.Add(2, Side.SELL, Long.MAX_VALUE, 1));
        assertEquals(OptionalLong.of(0), project(book).snapshot().spreadTicks());
        book.apply(new BookEvent.Replace(2, 3, 1, 1));
        assertEquals(OptionalLong.of(1 - Long.MAX_VALUE), project(book).snapshot().spreadTicks());
        assertEquals(Long.MAX_VALUE, project(book).snapshot().bids().getFirst().totalQuantity());
    }

    @Test void projectionIsDetachedImmutableAndHonoursSourceDepth() {
        var book = new OrderBook();
        SCENARIO.forEach(book::apply);
        var projection = project(book);
        assertThrows(UnsupportedOperationException.class, () -> projection.snapshot().bids().clear());
        assertThrows(UnsupportedOperationException.class, () -> projection.snapshot().asks().clear());
        book.apply(new BookEvent.Delete(1));
        assertEquals(OptionalLong.of(50), projection.quantityAhead(2));
        assertEquals(90, projection.snapshot().bids().getFirst().totalQuantity());
        var shallow = new L2Projection(book.snapshot(1));
        assertEquals(1, shallow.snapshot().asks().size());
        assertEquals(OptionalLong.empty(), shallow.quantityAhead(6));
        assertThrows(NullPointerException.class, () -> new L2Projection(null));
    }
}
