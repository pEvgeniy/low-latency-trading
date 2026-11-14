package org.hft.experiments.pipeline;

import org.hft.experiments.orderbook.BookEvent;
import org.hft.experiments.orderbook.BookSnapshot;
import org.hft.experiments.orderbook.OrderBook;
import java.util.Objects;

/**
 * Single-thread application recovery for one trusted, immutable sequence-numbered feed.
 * Snapshot sequence means "all events through S included"; snapshots must be full and
 * from the same stream/epoch. The caller provides these guarantees, not a checksum.
 * Live data is not buffered during recovery: it must be obtained again by explicit replay.
 */
public final class RecoveringBook {
    public enum State { SYNCED, DESYNCED, RECOVERING }
    public record Checkpoint(long sequence, BookSnapshot snapshot) {
        public Checkpoint {
            requireSequence(sequence);
            Objects.requireNonNull(snapshot, "snapshot");
        }
    }
    public record View(State state, long lastApplied, long knownPublished, long recoveryLastApplied,
                       long recoveryThrough, String issue, BookSnapshot snapshot, String checksum) { }

    private OrderBook active = new OrderBook();
    private OrderBook candidate;
    private State state = State.SYNCED;
    private long lastApplied, knownPublished, recoveryLastApplied, recoveryThrough;
    private String issue;

    public void onLive(L3Codec.Event event) {
        Objects.requireNonNull(event, "event");
        requireEventSequence(event.sequence());
        knownPublished = Math.max(knownPublished, event.sequence());
        if (state != State.SYNCED) {
            if (state == State.RECOVERING) recoveryThrough = Math.max(recoveryThrough, knownPublished);
            return;
        }
        // A repeated/stale sequence is never applied twice. Payload identity per sequence is trusted.
        if (event.sequence() <= lastApplied) return;
        if (event.sequence() != lastApplied + 1) {
            state = State.DESYNCED; issue = "Live gap: expected " + (lastApplied + 1) + ", got " + event.sequence();
            return;
        }
        try { active.apply(event.change()); lastApplied = event.sequence(); }
        catch (RuntimeException error) { state = State.DESYNCED; issue = error.toString(); }
    }

    /** Ordered end-of-batch/stream signal, after all earlier callbacks; not an asynchronous clock tick. */
    public void onPublishedWatermark(long sequence) {
        requireSequence(sequence);
        knownPublished = Math.max(knownPublished, sequence);
        if (state == State.SYNCED && knownPublished > lastApplied) {
            state = State.DESYNCED; issue = "Missing tail: published through " + knownPublished;
        } else if (state == State.RECOVERING) recoveryThrough = Math.max(recoveryThrough, knownPublished);
    }

    /** Build and validate a fresh candidate before changing any currently observable state. */
    public void beginRecovery(Checkpoint checkpoint, long replayThrough) {
        Objects.requireNonNull(checkpoint, "checkpoint");
        requireSequence(replayThrough);
        if (replayThrough < checkpoint.sequence()) throw new IllegalArgumentException("Target precedes snapshot");
        OrderBook rebuilt = new OrderBook();
        for (var levels : java.util.List.of(checkpoint.snapshot().bids(), checkpoint.snapshot().asks()))
            for (var level : levels)
                for (var order : level.orders())
                    rebuilt.apply(new BookEvent.Add(order.orderId(), order.side(), order.priceTicks(), order.remainingQuantity()));
        // Reject duplicate IDs, wrong side/price, totals, sorting, duplicate/empty levels. FIFO is loaded in order.
        if (!rebuilt.snapshot(Integer.MAX_VALUE).equals(checkpoint.snapshot())
                || (checkpoint.sequence() == 0 && (!checkpoint.snapshot().bids().isEmpty()
                || !checkpoint.snapshot().asks().isEmpty())))
            throw new IllegalArgumentException("Inconsistent full snapshot");
        candidate = rebuilt;
        recoveryLastApplied = checkpoint.sequence();
        recoveryThrough = Math.max(Math.max(replayThrough, knownPublished), lastApplied);
        knownPublished = Math.max(knownPublished, recoveryThrough);
        issue = null;
        state = State.RECOVERING;
    }

    public void onReplay(L3Codec.Event event) {
        Objects.requireNonNull(event, "event");
        requireEventSequence(event.sequence());
        if (state != State.RECOVERING) throw new IllegalStateException("No active recovery");
        if (issue != null || event.sequence() <= recoveryLastApplied) return;
        if (event.sequence() > recoveryThrough || event.sequence() != recoveryLastApplied + 1) {
            issue = "Replay gap/target violation: expected " + (recoveryLastApplied + 1) + ", got " + event.sequence();
            return; // Remain RECOVERING; a new snapshot/replay attempt is required.
        }
        try { candidate.apply(event.change()); recoveryLastApplied = event.sequence(); }
        catch (RuntimeException error) { issue = error.toString(); }
    }

    /** Atomic promotion at the application API boundary; partial candidates are never the active book. */
    public boolean completeRecovery() {
        if (state != State.RECOVERING || issue != null || recoveryLastApplied != recoveryThrough) return false;
        active = candidate;
        candidate = null;
        lastApplied = recoveryLastApplied;
        state = State.SYNCED;
        return true;
    }

    public View view() {
        return new View(state, lastApplied, knownPublished, recoveryLastApplied, recoveryThrough,
                issue, active.snapshot(Integer.MAX_VALUE), active.checksum());
    }

    public BookSnapshot recoverySnapshot() {
        if (candidate == null) throw new IllegalStateException("No recovery candidate");
        return candidate.snapshot(Integer.MAX_VALUE);
    }

    private static void requireSequence(long sequence) {
        if (sequence < 0 || sequence == Long.MAX_VALUE) throw new IllegalArgumentException("Sequence outside 0..MAX-1");
    }
    private static void requireEventSequence(long sequence) {
        requireSequence(sequence);
        if (sequence == 0) throw new IllegalArgumentException("Event sequence must be positive");
    }
}
