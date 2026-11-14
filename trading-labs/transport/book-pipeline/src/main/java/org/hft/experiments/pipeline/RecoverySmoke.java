package org.hft.experiments.pipeline;

import org.hft.experiments.orderbook.OrderBook;
import java.time.Duration;
import java.util.List;

/** Deterministic loss between a verified Aeron callback and the application, not UDP packet loss. */
public final class RecoverySmoke {
    public record Result(int callbacks, long snapshotSequence, long missingMiddle, long missingTail,
                         boolean secondGapBlocked, boolean tailInvisibleWithoutWatermark, String checksum) { }
    private RecoverySmoke() { }

    public static Result run() throws Exception {
        var events = DeterministicFeed.events(100);
        int middle = 403, snapshotSequence = 397, secondGap = 410;
        var mid = new RecoveringBook();
        var tail = new RecoveringBook();
        List<Integer> received = SbeReplaySmoke.deliver("aeron:ipc", false, events, List.of(event -> {
            if (event.sequence() != middle) mid.onLive(event);
            if (event.sequence() != events.size()) tail.onLive(event);
        }), Duration.ofSeconds(10));
        require(mid.view().state() == RecoveringBook.State.DESYNCED && mid.view().lastApplied() == middle - 1,
                "Interior gap did not freeze book");
        require(tail.view().state() == RecoveringBook.State.SYNCED && tail.view().lastApplied() == events.size() - 1,
                "Unannounced tail cannot be inferred from prior callbacks");
        var frozen = mid.view().snapshot();
        var source = new OrderBook();
        for (int i = 0; i < snapshotSequence; i++) source.apply(events.get(i).change());
        var checkpoint = new RecoveringBook.Checkpoint(snapshotSequence, source.snapshot(Integer.MAX_VALUE));
        mid.beginRecovery(checkpoint, events.size());
        for (int i = snapshotSequence; i < events.size(); i++)
            if (events.get(i).sequence() != secondGap) mid.onReplay(events.get(i));
        boolean blocked = mid.view().state() == RecoveringBook.State.RECOVERING && !mid.completeRecovery();
        require(blocked && mid.view().recoveryLastApplied() == secondGap - 1, "Second gap did not freeze recovery");
        require(mid.view().snapshot().equals(frozen), "Partial candidate leaked into active book");
        mid.beginRecovery(checkpoint, events.size()); // explicit restart after broken replay
        replay(mid, events, snapshotSequence);
        require(mid.completeRecovery(), "Recovery could not complete");

        tail.onPublishedWatermark(events.size()); // external ordered evidence of the missing final event
        require(tail.view().state() == RecoveringBook.State.DESYNCED, "Tail watermark failed");
        tail.beginRecovery(checkpoint, events.size());
        replay(tail, events, snapshotSequence);
        require(tail.completeRecovery(), "Tail recovery could not complete");
        var direct = new OrderBook();
        events.forEach(event -> direct.apply(event.change()));
        for (var book : List.of(mid, tail)) {
            require(book.view().state() == RecoveringBook.State.SYNCED && book.view().lastApplied() == events.size()
                    && book.view().snapshot().equals(direct.snapshot(Integer.MAX_VALUE))
                    && book.view().checksum().equals(direct.checksum()), "Final full replay mismatch");
            book.onLive(events.getLast()); // duplicate after recovery also cannot mutate the book
            require(book.view().snapshot().equals(direct.snapshot(Integer.MAX_VALUE)), "Duplicate applied twice");
        }
        return new Result(received.getFirst(), snapshotSequence, middle, events.size(), blocked, true, direct.checksum());
    }

    private static void replay(RecoveringBook book, List<L3Codec.Event> events, int snapshotSequence) {
        for (int i = snapshotSequence; i < events.size(); i++) {
            var event = events.get(i);
            book.onReplay(event);
            book.onReplay(event); // every replayed fact is deliberately delivered twice
        }
    }
    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
    public static void main(String[] args) throws Exception {
        System.out.println("Application recovery PASS: " + run());
    }
}
