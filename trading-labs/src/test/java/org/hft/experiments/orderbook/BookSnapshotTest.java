package org.hft.experiments.orderbook;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class BookSnapshotTest {
    @Test
    void emptyAndZeroDepthSnapshotsAreEmpty() {
        OrderBook book = new OrderBook();
        BookSnapshot empty = new BookSnapshot(List.of(), List.of());
        assertEquals(empty, book.snapshot(Integer.MAX_VALUE));
        book.apply(new BookEvent.Add(1, Side.BUY, 100, 5));
        assertEquals(empty, book.snapshot(0));
        assertEquals(5, book.find(1).orElseThrow().remainingQuantity());
    }

    @Test
    void snapshotOrdersLevelsBestFirstAndPreservesFifoAndTotals() {
        OrderBook book = new OrderBook();
        book.apply(new BookEvent.Add(1, Side.BUY, 100, 5));
        book.apply(new BookEvent.Add(2, Side.SELL, 104, 2));
        book.apply(new BookEvent.Add(3, Side.BUY, 101, 7));
        book.apply(new BookEvent.Add(4, Side.SELL, 103, 8));
        book.apply(new BookEvent.Add(5, Side.BUY, 101, 3));
        book.apply(new BookEvent.Add(6, Side.BUY, 99, 1));
        BookSnapshot.Level bid101 = new BookSnapshot.Level(101, 10,
                List.of(new Order(3, Side.BUY, 101, 7), new Order(5, Side.BUY, 101, 3)));
        BookSnapshot.Level bid100 = new BookSnapshot.Level(100, 5, List.of(new Order(1, Side.BUY, 100, 5)));
        BookSnapshot.Level bid99 = new BookSnapshot.Level(99, 1, List.of(new Order(6, Side.BUY, 99, 1)));
        BookSnapshot.Level ask103 = new BookSnapshot.Level(103, 8, List.of(new Order(4, Side.SELL, 103, 8)));
        BookSnapshot.Level ask104 = new BookSnapshot.Level(104, 2, List.of(new Order(2, Side.SELL, 104, 2)));
        assertEquals(new BookSnapshot(List.of(bid101), List.of(ask103)), book.snapshot(1));
        assertEquals(new BookSnapshot(List.of(bid101, bid100), List.of(ask103, ask104)), book.snapshot(2));
        assertEquals(new BookSnapshot(List.of(bid101, bid100, bid99), List.of(ask103, ask104)),
                book.snapshot(Integer.MAX_VALUE));
    }

    @Test
    void invalidDepthDoesNotChangeStateOrChecksum() {
        OrderBook book = oneBuy();
        BookSnapshot before = book.snapshot(Integer.MAX_VALUE);
        String checksum = book.checksum();
        assertThrows(IllegalArgumentException.class, () -> book.snapshot(-1));
        assertEquals(before, book.snapshot(Integer.MAX_VALUE));
        assertEquals(checksum, book.checksum());
    }

    @Test
    void nestedSnapshotListsAreImmutableAndDetachedFromBook() {
        OrderBook book = oneBuy();
        BookSnapshot snapshot = book.snapshot(10);
        assertThrows(UnsupportedOperationException.class, () -> snapshot.bids().clear());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.asks().clear());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.bids().getFirst().orders().clear());
        book.apply(new BookEvent.Execute(1, 2));
        book.apply(new BookEvent.Delete(1));
        assertEquals(5, snapshot.bids().getFirst().totalQuantity());
        assertEquals(List.of(new Order(1, Side.BUY, 100, 5)), snapshot.bids().getFirst().orders());
    }

    @Test
    void snapshotRecordsDefensivelyCopyCallerLists() {
        List<Order> orders = new ArrayList<>(List.of(new Order(1, Side.BUY, 100, 5)));
        BookSnapshot.Level level = new BookSnapshot.Level(100, 5, orders);
        List<BookSnapshot.Level> levels = new ArrayList<>(List.of(level));
        BookSnapshot snapshot = new BookSnapshot(levels, List.of());
        orders.clear();
        levels.clear();
        assertEquals(1, snapshot.bids().size());
        assertEquals(List.of(new Order(1, Side.BUY, 100, 5)), snapshot.bids().getFirst().orders());
    }

    @Test
    void checksumMatchesCanonicalV1GoldenValues() {
        // Independently computed SHA-256 over the documented big-endian v1 format.
        assertEquals("d558808cd211cdce1ca1784416662fc6606c2c619dbcbfd0253898cc10da6fa2",
                new OrderBook().checksum());
        assertEquals("065982f71f2bfb1212a6806356a59dd9b8215186ed6335338585488ba0326ddb",
                oneBuy().checksum());
    }

    @Test
    void checksumDependsOnStateRatherThanHistoryOrSnapshotDepth() {
        OrderBook direct = oneBuy();
        OrderBook otherHistory = new OrderBook();
        otherHistory.apply(new BookEvent.Add(99, Side.SELL, 200, 1));
        otherHistory.apply(new BookEvent.Delete(99));
        otherHistory.apply(new BookEvent.Add(1, Side.BUY, 100, 8));
        otherHistory.apply(new BookEvent.Execute(1, 3));
        String checksum = direct.checksum();
        direct.snapshot(0);
        direct.snapshot(1);
        assertEquals(checksum, direct.checksum());
        assertEquals(direct.snapshot(Integer.MAX_VALUE), otherHistory.snapshot(Integer.MAX_VALUE));
        assertEquals(checksum, otherHistory.checksum());
    }

    @Test
    void checksumIncludesDeepLevelsAndFifo() {
        OrderBook book = oneBuy();
        String before = book.checksum();
        book.apply(new BookEvent.Add(2, Side.BUY, 99, 1));
        assertEquals(oneBuy().snapshot(1), book.snapshot(1));
        assertNotEquals(before, book.checksum());

        OrderBook first = oneBuy();
        first.apply(new BookEvent.Add(2, Side.BUY, 100, 5));
        OrderBook reversed = new OrderBook();
        reversed.apply(new BookEvent.Add(2, Side.BUY, 100, 5));
        reversed.apply(new BookEvent.Add(1, Side.BUY, 100, 5));
        assertEquals(first.levelQuantity(Side.BUY, 100), reversed.levelQuantity(Side.BUY, 100));
        assertNotEquals(first.checksum(), reversed.checksum());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("differentOrders")
    void checksumIncludesEveryOrderComponent(String component, BookEvent.Add changed) {
        OrderBook other = new OrderBook();
        other.apply(changed);
        assertNotEquals(oneBuy().checksum(), other.checksum());
    }

    private static Stream<Arguments> differentOrders() {
        return Stream.of(
                arguments("ID", new BookEvent.Add(2, Side.BUY, 100, 5)),
                arguments("side", new BookEvent.Add(1, Side.SELL, 100, 5)),
                arguments("price", new BookEvent.Add(1, Side.BUY, 101, 5)),
                arguments("quantity", new BookEvent.Add(1, Side.BUY, 100, 6)));
    }

    private static OrderBook oneBuy() {
        OrderBook book = new OrderBook();
        book.apply(new BookEvent.Add(1, Side.BUY, 100, 5));
        return book;
    }
}
