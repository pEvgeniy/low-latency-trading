package org.hft.experiments.pipeline;

import org.agrona.DirectBuffer;
import org.hft.experiments.orderbook.BookSnapshot;
import org.hft.experiments.orderbook.OrderBook;

/** Single writer, including queries. A rejected event permanently freezes this reconstruction. */
public final class BookReconstructor {
    public enum State { SYNCED, DESYNCED }
    public record Result(State state, long expectedSequence, String rejection,
                         BookSnapshot snapshot, String checksum) { }
    private final OrderBook book = new OrderBook();
    private final L3Codec codec = new L3Codec();
    private long expectedSequence;
    private State state = State.SYNCED;
    private String rejection;

    public BookReconstructor(long firstSequence) {
        if (firstSequence <= 0) throw new IllegalArgumentException("firstSequence");
        expectedSequence = firstSequence;
    }

    public void onFrame(DirectBuffer buffer, int offset, int length) {
        if (state == State.DESYNCED) return;
        try {
            onEvent(codec.decode(buffer, offset, length));
        } catch (RuntimeException error) {
            reject(error.toString());
        }
    }

    public void onEvent(L3Codec.Event event) {
        if (state == State.DESYNCED) return;
        if (event.sequence() != expectedSequence) {
            reject("Expected sequence " + expectedSequence + ", received " + event.sequence());
            return;
        }
        // Reserve the next sequence before mutation: do not overflow after applying an event.
        if (expectedSequence == Long.MAX_VALUE) {
            reject("Sequence exhausted; a new stream is required");
            return;
        }
        try {
            book.apply(event.change());
            expectedSequence++;
        } catch (RuntimeException error) {
            // OrderBook guarantees validation failures leave the complete state unchanged.
            reject(error.toString());
        }
    }

    public void reject(String reason) {
        if (state == State.SYNCED) { state = State.DESYNCED; rejection = reason; }
    }

    public Result result() {
        return new Result(state, expectedSequence, rejection, book.snapshot(Integer.MAX_VALUE), book.checksum());
    }
}
