package org.hft.experiments.pipeline;

import org.hft.experiments.orderbook.BookEvent;
import org.hft.experiments.orderbook.L2Projection;
import org.hft.experiments.orderbook.Side;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class L2ProjectionFreezeTest {
    @Test void gapAndInvalidEventFreezeL2AndQueueIncludingLaterEvents() {
        for (boolean gap : new boolean[]{true, false}) {
            var book = new BookReconstructor(1);
            book.onEvent(new L3Codec.Event(1, new BookEvent.Add(1, Side.BUY, 100, 60)));
            book.onEvent(new L3Codec.Event(2, new BookEvent.Add(2, Side.BUY, 100, 40)));
            book.onEvent(new L3Codec.Event(3, new BookEvent.Add(3, Side.SELL, 101, 30)));
            var before = new L2Projection(book.result().snapshot());
            book.onEvent(gap
                    ? new L3Codec.Event(5, new BookEvent.Delete(1))
                    : new L3Codec.Event(4, new BookEvent.Execute(1, 61)));
            assertEquals(BookReconstructor.State.DESYNCED, book.result().state());
            assertEquals(4, book.result().expectedSequence());
            assertFrozen(before, new L2Projection(book.result().snapshot()));
            book.onEvent(new L3Codec.Event(4, new BookEvent.Delete(1)));
            assertFrozen(before, new L2Projection(book.result().snapshot()));
        }
    }

    private static void assertFrozen(L2Projection before, L2Projection after) {
        assertEquals(before.snapshot(), after.snapshot());
        assertEquals(before.quantityAhead(2), after.quantityAhead(2));
        assertEquals(before.snapshot().spreadTicks(), after.snapshot().spreadTicks());
    }
}
