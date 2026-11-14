package org.hft.experiments.itch;

import org.hft.experiments.orderbook.Order;
import org.hft.experiments.orderbook.Side;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.OptionalLong;

import static org.hft.experiments.itch.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class AdapterTest {
    private final Itch50Decoder decoder = new Itch50Decoder();
    private static ItchOrderBookAdapter adapter() { return new ItchOrderBookAdapter(TARGET, 1); }
    private void apply(ItchOrderBookAdapter adapter, byte[] bytes) { adapter.apply(decoder.decode(ByteBuffer.wrap(bytes))); }

    @Test void attributedAddAndReplacePreserveSideUseAbsoluteSizeAndMoveToFifoTail() {
        var adapter = adapter();
        apply(adapter, add('F', TARGET, 1, 'B', 100, 60));
        apply(adapter, add(2, 'B', 100, 40));
        apply(adapter, replace(1, 3, 100, 25));
        assertEquals(List.of(new Order(2, Side.BUY, 100, 40), new Order(3, Side.BUY, 100, 25)),
                adapter.snapshot().bids().getFirst().orders());
        assertEquals(65, adapter.projection().snapshot().bids().getFirst().totalQuantity());
        assertEquals(OptionalLong.of(40), adapter.projection().quantityAhead(3));
        apply(adapter, replace(3, 4, 99, 15));
        apply(adapter, execute(4, 5)); // Subsequent updates must use the new reference.
        assertEquals(new Order(4, Side.BUY, 99, 10), adapter.snapshot().bids().get(1).orders().getFirst());
        assertEquals(OptionalLong.empty(), adapter.projection().quantityAhead(1));
        var before = adapter.snapshot();
        assertThrows(java.util.NoSuchElementException.class, () -> apply(adapter, delete(3)));
        assertEquals(before, adapter.snapshot());
    }

    @Test void executeWithPriceReducesOriginalLevelEvenWhenNotPrintable() {
        for (char printable : new char[]{'Y', 'N'}) {
            var adapter = adapter();
            apply(adapter, add(1, 'S', 101, 30));
            apply(adapter, execute('C', TARGET, 1, 10, printable, 100));
            assertEquals(new Order(1, Side.SELL, 101, 20), adapter.snapshot().asks().getFirst().orders().getFirst());
            apply(adapter, execute(1, 20));
            assertTrue(adapter.snapshot().asks().isEmpty());
        }
    }

    @Test void partialCancelPreservesQueueAndZeroDisplaySizeDeletesOrder() {
        var adapter = adapter();
        apply(adapter, add(1, 'B', 100, 60)); apply(adapter, add(2, 'B', 100, 40));
        apply(adapter, cancel(1, 10));
        assertEquals(OptionalLong.of(50), adapter.projection().quantityAhead(2));
        apply(adapter, cancel(1, 50));
        assertEquals(OptionalLong.of(0), adapter.projection().quantityAhead(2));
        apply(adapter, delete(2));
        assertTrue(adapter.snapshot().bids().isEmpty());
    }

    @Test void invalidReplacementOrCancelPreservesExactSnapshotAndFifo() {
        var adapter = adapter();
        apply(adapter, add(1, 'S', 101, 30)); apply(adapter, add(2, 'S', 101, 40));
        var before = adapter.snapshot();
        for (byte[] invalid : List.of(replace(1, 2, 100, 5), replace(1, 1, 100, 5),
                replace(1, 3, 0, 5), replace(1, 3, 100, 0),
                cancel(1, 31), cancel(1, 0), execute(1, 31))) {
            assertThrows(IllegalArgumentException.class, () -> apply(adapter, invalid));
            assertEquals(before, adapter.snapshot());
        }
    }

    @Test void foreignInstrumentAndAdministrativeEventsDoNotTouchTargetBook() {
        var adapter = adapter();
        apply(adapter, add(1, 'B', 100, 60));
        var before = adapter.snapshot();
        apply(adapter, add('F', 8, 1, 'S', 200, 7));
        apply(adapter, execute('E', 8, 1, 6, '\0', 0));
        apply(adapter, systemEvent()); apply(adapter, directory());
        assertEquals(before, adapter.snapshot());
    }

    @Test void explicitPriceUnitsPerTickRejectsRoundingAndKeepsUnsigned32BitQuantities() {
        var adapter = new ItchOrderBookAdapter(TARGET, 100);
        apply(adapter, add(1, 'B', 10000, 0xffff_ffffL));
        assertEquals(new Order(1, Side.BUY, 100, 0xffff_ffffL), adapter.snapshot().bids().getFirst().orders().getFirst());
        var before = adapter.snapshot();
        assertThrows(IllegalArgumentException.class, () -> apply(adapter, replace(1, 2, 10001, 1)));
        assertEquals(before, adapter.snapshot());
        assertThrows(IllegalArgumentException.class, () -> new ItchOrderBookAdapter(0, 1));
        assertThrows(IllegalArgumentException.class, () -> new ItchOrderBookAdapter(TARGET, 0));
    }

    @Test void unsignedWireReferencesOutsideExistingDomainRangeAreRejectedWithoutTruncation() {
        var adapter = adapter();
        for (long id : new long[]{0, Long.MIN_VALUE, -1L}) {
            byte[] bytes = add(id, 'B', 100, 1);
            assertEquals(id, assertInstanceOf(Itch50Decoder.Add.class, decoder.decode(ByteBuffer.wrap(bytes))).orderReference());
            assertThrows(IllegalArgumentException.class, () -> apply(adapter, bytes));
            assertTrue(adapter.snapshot().bids().isEmpty());
        }
        apply(adapter, add(Long.MAX_VALUE, 'B', 100, 1));
        assertEquals(Long.MAX_VALUE, adapter.snapshot().bids().getFirst().orders().getFirst().orderId());
    }
}
