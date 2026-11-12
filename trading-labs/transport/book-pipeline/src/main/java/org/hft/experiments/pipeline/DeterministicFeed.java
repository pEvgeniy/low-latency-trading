package org.hft.experiments.pipeline;

import org.hft.experiments.orderbook.BookEvent;
import org.hft.experiments.orderbook.Side;
import java.util.ArrayList;
import java.util.List;

/** Small live book, repeated ID reuse, both sides, same-price FIFO replacement and full execution. */
public final class DeterministicFeed {
    private DeterministicFeed() { }

    public static List<L3Codec.Event> events(int cycles) {
        if (cycles <= 0) throw new IllegalArgumentException("cycles");
        var events = new ArrayList<L3Codec.Event>();
        for (int i = 0; i < cycles; i++) {
            Side side = i % 2 == 0 ? Side.BUY : Side.SELL;
            for (BookEvent change : List.of(
                    new BookEvent.Add(1, side, 100, 10),
                    new BookEvent.Add(2, side, 100, 20),
                    new BookEvent.Execute(1, 2),
                    new BookEvent.CancelPartial(2, 3),
                    new BookEvent.Replace(1, 3, 100, 9),
                    new BookEvent.Delete(2),
                    new BookEvent.Execute(3, 9),
                    new BookEvent.Add(4L + i, side, 99L + i, 7))) {
                events.add(new L3Codec.Event(events.size() + 1L, change));
            }
        }
        return List.copyOf(events);
    }
}
