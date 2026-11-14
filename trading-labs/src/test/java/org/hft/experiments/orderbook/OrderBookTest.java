package org.hft.experiments.orderbook;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.OptionalLong;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class OrderBookTest {
    private final OrderBook book = new OrderBook();

    @Test
    void emptyBookHasNoPricesOrOrders() {
        assertTrue(book.bestBid().isEmpty());
        assertTrue(book.bestAsk().isEmpty());
        assertTrue(book.find(1).isEmpty());
        assertTrue(book.find(0).isEmpty());
        assertEquals(0, book.levelQuantity(Side.BUY, 100));
        assertEquals(List.of(), book.orders(Side.SELL, 100));
    }

    @Test
    void addsAcrossSidesAndLevelsAndUpdatesBestPricesOnRemoval() {
        book.apply(new BookEvent.Add(1, Side.BUY, 100, 5));
        book.apply(new BookEvent.Add(2, Side.BUY, 101, 7));
        book.apply(new BookEvent.Add(3, Side.BUY, 101, 3));
        book.apply(new BookEvent.Add(4, Side.SELL, 103, 9));
        book.apply(new BookEvent.Add(5, Side.SELL, 104, 2));
        assertEquals(OptionalLong.of(101), book.bestBid());
        assertEquals(OptionalLong.of(103), book.bestAsk());
        assertEquals(10, book.levelQuantity(Side.BUY, 101));
        book.apply(new BookEvent.Delete(2));
        assertTrue(book.find(2).isEmpty());
        assertEquals(OptionalLong.of(101), book.bestBid());
        book.apply(new BookEvent.Delete(3));
        assertEquals(OptionalLong.of(100), book.bestBid());
        assertEquals(0, book.levelQuantity(Side.BUY, 101));
        book.apply(new BookEvent.Delete(1));
        assertTrue(book.bestBid().isEmpty());
        book.apply(new BookEvent.Delete(4));
        assertEquals(OptionalLong.of(104), book.bestAsk());
        book.apply(new BookEvent.Delete(5));
        assertTrue(book.bestAsk().isEmpty());
    }

    @Test
    void enforcesGlobalUniquenessAndAllowsReuseAfterDeletion() {
        book.apply(new BookEvent.Add(1, Side.BUY, 100, 5));
        for (Side side : Side.values()) {
            assertThrows(IllegalArgumentException.class,
                    () -> book.apply(new BookEvent.Add(1, side, 200, 7)));
            assertTrue(book.orders(side, 200).isEmpty());
        }
        assertEquals(5, book.find(1).orElseThrow().remainingQuantity());
        book.apply(new BookEvent.Delete(1));
        book.apply(new BookEvent.Add(1, Side.SELL, 200, 7));
        assertTrue(book.bestBid().isEmpty());
        assertEquals(Side.SELL, book.find(1).orElseThrow().side());
    }

    @ParameterizedTest
    @EnumSource(Side.class)
    void executionAndCancellationTargetSpecifiedIdAndPreserveFifo(Side side) {
        book.apply(new BookEvent.Add(1, side, 100, 5));
        book.apply(new BookEvent.Add(2, side, 100, 7));
        List<Order> oldSnapshot = book.orders(side, 100);
        book.apply(new BookEvent.Execute(2, 2));
        book.apply(new BookEvent.CancelPartial(1, 1));
        assertEquals(List.of(new Order(1, side, 100, 4), new Order(2, side, 100, 5)),
                book.orders(side, 100));
        assertEquals(5, book.find(2).orElseThrow().remainingQuantity());
        assertEquals(9, book.levelQuantity(side, 100));
        assertEquals(7, oldSnapshot.get(1).remainingQuantity());
        assertThrows(UnsupportedOperationException.class, oldSnapshot::clear);
        book.apply(new BookEvent.Execute(1, 4));
        assertTrue(book.find(1).isEmpty());
        book.apply(new BookEvent.Execute(2, 5));
        assertTrue(book.find(2).isEmpty());
        assertTrue(book.bestBid().isEmpty());
        assertTrue(book.bestAsk().isEmpty());
        book.apply(new BookEvent.Add(2, side, 100, 1));
        book.apply(new BookEvent.Delete(2));
        assertTrue(book.orders(side, 100).isEmpty());
    }

    @ParameterizedTest
    @EnumSource(Side.class)
    void replacePreservesSideAndJoinsTargetTail(Side side) {
        book.apply(new BookEvent.Add(1, side, 100, 5));
        book.apply(new BookEvent.Add(2, side, 101, 7));
        book.apply(new BookEvent.Replace(1, 3, 101, 9));
        assertTrue(book.find(1).isEmpty());
        assertEquals(0, book.levelQuantity(side, 100));
        assertEquals(List.of(new Order(2, side, 101, 7), new Order(3, side, 101, 9)),
                book.orders(side, 101));
        assertEquals(OptionalLong.of(101), side == Side.BUY ? book.bestBid() : book.bestAsk());
        book.apply(new BookEvent.Replace(3, 4, 102, 2));
        assertEquals(List.of(new Order(4, side, 102, 2)), book.orders(side, 102));
        assertTrue(book.find(3).isEmpty());
    }

    @Test
    void samePriceReplaceGetsNewPriorityAndChecksFinalNotIntermediateVolume() {
        book.apply(new BookEvent.Add(1, Side.BUY, 100, Long.MAX_VALUE - 1));
        book.apply(new BookEvent.Add(2, Side.BUY, 100, 1));
        book.apply(new BookEvent.Replace(1, 3, 100, Long.MAX_VALUE - 1));
        assertEquals(List.of(new Order(2, Side.BUY, 100, 1),
                new Order(3, Side.BUY, 100, Long.MAX_VALUE - 1)), book.orders(Side.BUY, 100));
        assertEquals(Long.MAX_VALUE, book.levelQuantity(Side.BUY, 100));
        book.apply(new BookEvent.Delete(2));
        book.apply(new BookEvent.Replace(3, 4, 100, Long.MAX_VALUE));
        assertEquals(List.of(new Order(4, Side.BUY, 100, Long.MAX_VALUE)), book.orders(Side.BUY, 100));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidEvents")
    void invalidEventsLeaveEntireObservableStateUnchanged(
            String scenario, BookEvent event, Class<? extends RuntimeException> expectedError) {
        book.apply(new BookEvent.Add(1, Side.BUY, 100, 5));
        book.apply(new BookEvent.Add(2, Side.BUY, 101, Long.MAX_VALUE));
        book.apply(new BookEvent.Add(3, Side.SELL, 102, 7));
        BookSnapshot before = book.snapshot(Integer.MAX_VALUE);
        String checksumBefore = book.checksum();
        List<Order> bids100 = book.orders(Side.BUY, 100);
        List<Order> bids101 = book.orders(Side.BUY, 101);
        List<Order> asks102 = book.orders(Side.SELL, 102);
        assertThrows(expectedError, () -> book.apply(event));
        assertEquals(before, book.snapshot(Integer.MAX_VALUE));
        assertEquals(checksumBefore, book.checksum());
        assertEquals(bids100, book.orders(Side.BUY, 100));
        assertEquals(bids101, book.orders(Side.BUY, 101));
        assertEquals(asks102, book.orders(Side.SELL, 102));
        assertEquals(OptionalLong.of(101), book.bestBid());
        assertEquals(OptionalLong.of(102), book.bestAsk());
        for (Order order : List.of(bids100.getFirst(), bids101.getFirst(), asks102.getFirst())) {
            assertEquals(order, book.find(order.orderId()).orElseThrow());
            assertEquals(order.remainingQuantity(), book.levelQuantity(order.side(), order.priceTicks()));
        }
        assertTrue(book.find(4).isEmpty());
        assertTrue(book.orders(Side.SELL, 103).isEmpty());
    }

    private static Stream<Arguments> invalidEvents() {
        return Stream.of(
                arguments("ADD: zero ID", new BookEvent.Add(0, Side.BUY, 100, 1), IllegalArgumentException.class),
                arguments("ADD: null side", new BookEvent.Add(4, null, 100, 1), NullPointerException.class),
                arguments("ADD: zero price", new BookEvent.Add(4, Side.BUY, 0, 1), IllegalArgumentException.class),
                arguments("ADD: negative quantity", new BookEvent.Add(4, Side.BUY, 100, -1), IllegalArgumentException.class),
                arguments("ADD: global duplicate ID", new BookEvent.Add(1, Side.SELL, 103, 1), IllegalArgumentException.class),
                arguments("ADD: level overflow", new BookEvent.Add(4, Side.BUY, 101, 1), ArithmeticException.class),
                arguments("EXECUTE: zero quantity", new BookEvent.Execute(1, 0), IllegalArgumentException.class),
                arguments("EXECUTE: negative quantity", new BookEvent.Execute(1, -1), IllegalArgumentException.class),
                arguments("EXECUTE: excessive quantity", new BookEvent.Execute(1, 6), IllegalArgumentException.class),
                arguments("EXECUTE: unknown ID", new BookEvent.Execute(99, 1), NoSuchElementException.class),
                arguments("CANCEL_PARTIAL: zero quantity", new BookEvent.CancelPartial(1, 0), IllegalArgumentException.class),
                arguments("CANCEL_PARTIAL: negative quantity", new BookEvent.CancelPartial(1, -1), IllegalArgumentException.class),
                arguments("CANCEL_PARTIAL: full quantity", new BookEvent.CancelPartial(1, 5), IllegalArgumentException.class),
                arguments("CANCEL_PARTIAL: excessive quantity", new BookEvent.CancelPartial(1, 6), IllegalArgumentException.class),
                arguments("CANCEL_PARTIAL: unknown ID", new BookEvent.CancelPartial(99, 1), NoSuchElementException.class),
                arguments("DELETE: unknown ID", new BookEvent.Delete(99), NoSuchElementException.class),
                arguments("REPLACE: unknown old ID", new BookEvent.Replace(99, 4, 100, 1), NoSuchElementException.class),
                arguments("REPLACE: zero new ID", new BookEvent.Replace(1, 0, 100, 1), IllegalArgumentException.class),
                arguments("REPLACE: same ID", new BookEvent.Replace(1, 1, 100, 1), IllegalArgumentException.class),
                arguments("REPLACE: occupied new ID", new BookEvent.Replace(1, 3, 100, 1), IllegalArgumentException.class),
                arguments("REPLACE: zero price", new BookEvent.Replace(1, 4, 0, 1), IllegalArgumentException.class),
                arguments("REPLACE: zero quantity", new BookEvent.Replace(1, 4, 100, 0), IllegalArgumentException.class),
                arguments("REPLACE: target overflow", new BookEvent.Replace(1, 4, 101, 1), ArithmeticException.class));
    }

    @Test
    void sameLevelReplaceOverflowPreservesOriginalFifoAndIndex() {
        book.apply(new BookEvent.Add(1, Side.BUY, 100, 1));
        book.apply(new BookEvent.Add(2, Side.BUY, 100, Long.MAX_VALUE - 1));
        List<Order> before = book.orders(Side.BUY, 100);
        assertThrows(ArithmeticException.class, () -> book.apply(new BookEvent.Replace(1, 3, 100, 2)));
        assertEquals(before, book.orders(Side.BUY, 100));
        assertEquals(before.getFirst(), book.find(1).orElseThrow());
        assertTrue(book.find(3).isEmpty());
        assertEquals(Long.MAX_VALUE, book.levelQuantity(Side.BUY, 100));
    }

    @Test
    void rejectsNullAndInvalidQueriesAndUnknownMutationIds() {
        assertThrows(NullPointerException.class, () -> book.apply(null));
        assertThrows(NullPointerException.class, () -> book.orders(null, 100));
        assertThrows(NullPointerException.class, () -> book.levelQuantity(null, 100));
        assertThrows(IllegalArgumentException.class, () -> book.orders(Side.BUY, 0));
        assertThrows(IllegalArgumentException.class, () -> book.levelQuantity(Side.SELL, -1));
        assertThrows(NoSuchElementException.class, () -> book.apply(new BookEvent.Delete(1)));
        assertThrows(NoSuchElementException.class, () -> book.apply(new BookEvent.Execute(1, 1)));
        assertThrows(NoSuchElementException.class, () -> book.apply(new BookEvent.CancelPartial(1, 1)));
        assertThrows(NoSuchElementException.class, () -> book.apply(new BookEvent.Replace(1, 2, 100, 1)));
    }

    @Test
    void lockedAndCrossedBooksDoNotTriggerMatching() {
        book.apply(new BookEvent.Add(1, Side.BUY, 100, 1));
        book.apply(new BookEvent.Add(2, Side.SELL, 100, 1));
        assertEquals(book.bestBid(), book.bestAsk());
        book.apply(new BookEvent.Add(3, Side.BUY, 101, 1));
        assertEquals(OptionalLong.of(101), book.bestBid());
        assertEquals(OptionalLong.of(100), book.bestAsk());
        assertTrue(book.find(1).isPresent());
        assertTrue(book.find(2).isPresent());
        assertTrue(book.find(3).isPresent());
    }
}
