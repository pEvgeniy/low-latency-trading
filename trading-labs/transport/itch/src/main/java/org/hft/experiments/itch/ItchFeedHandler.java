package org.hft.experiments.itch;

import org.hft.experiments.orderbook.BookSnapshot;
import org.hft.experiments.orderbook.L2Projection;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.TreeMap;

import static org.hft.experiments.itch.SessionSequenceTracker.add;
import static org.hft.experiments.itch.SessionSequenceTracker.compare;

/**
 * Single-owner ITCH feed handler for supplied packet bytes, including deterministic replay.
 * Multicast and unicast responses share exactly one path.
 * Entire packet framing, ITCH lengths, session and sequencing are checked before active mutation.
 * A contiguous batch is applied to a temporary instance of the existing book and committed once.
 * Validation/domain errors or buffer overflow throw and leave ALL observable state unchanged.
 * No retry timers, sockets, concurrent callbacks or VM/resource-failure rollback guarantees.
 */
public final class ItchFeedHandler {
    public enum State {SYNCED, RECOVERING, ENDED}

    public record Gap(long firstSequence, long lastSequence) {
    }

    public record View(State state, String session, long firstSequence, long expectedSequence,
                       long knownNext, int bufferedMessages, long bufferedBytes, Optional<Gap> gap,
                       SessionSequenceTracker.Disposition lastDisposition,
                       BookSnapshot l3, L2Projection.Snapshot l2) {
    }

    private record Buffered(MoldUdp64Decoder.MessageBlock raw, Itch50Decoder.Message decoded) {
    }

    private final MoldUdp64Decoder mold = new MoldUdp64Decoder();
    private final Itch50Decoder itch = new Itch50Decoder();
    private final int maxBufferedMessages;
    private final long maxBufferedBytes;
    private SessionSequenceTracker tracker;
    private ItchOrderBookAdapter adapter;
    private NavigableMap<Long, Buffered> pending = new TreeMap<>(Long::compareUnsigned);
    private SessionSequenceTracker.Disposition lastDisposition;

    public ItchFeedHandler(String session, long firstSequence, int stockLocate, long priceUnitsPerTick,
                              int maxBufferedMessages, long maxBufferedBytes) {
        if (maxBufferedMessages < 0 || maxBufferedBytes < 0) throw new IllegalArgumentException("buffer limits");
        tracker = new SessionSequenceTracker(session, firstSequence);
        adapter = new ItchOrderBookAdapter(stockLocate, priceUnitsPerTick);
        this.maxBufferedMessages = maxBufferedMessages;
        this.maxBufferedBytes = maxBufferedBytes;
    }

    public void onMulticast(ByteBuffer packet) {
        onPacket(packet);
    }

    public void onUnicast(ByteBuffer response) {
        onPacket(response);
    }

    private void onPacket(ByteBuffer bytes) {
        onPacket(mold.decode(bytes));
    }

    // Internal orchestration entry: packets originate from the existing Mold decoder.
    void onPacket(MoldUdp64Decoder.Packet packet) {
        var decoded = new ArrayList<Buffered>();
        for (var message : packet.messages()) decoded.add(new Buffered(message, itch.decode(message.buffer())));
        var nextTracker = tracker.copy();
        var disposition = nextTracker.observe(packet);
        var nextPending = new TreeMap<Long, Buffered>(Long::compareUnsigned);
        nextPending.putAll(pending);
        for (int i = 0; i < decoded.size(); i++) {
            long sequence = add(packet.firstSequence(), i);
            if (compare(sequence, tracker.expectedSequence()) < 0) continue;
            var old = nextPending.putIfAbsent(sequence, decoded.get(i));
            if (old != null && !old.raw().equals(decoded.get(i).raw())) {
                throw new IllegalArgumentException("conflicting buffered payload at " + Long.toUnsignedString(sequence));
            }
        }

        var contiguous = new ArrayList<Buffered>();
        long next = tracker.expectedSequence();
        while (nextPending.containsKey(next)) {
            contiguous.add(nextPending.remove(next));
            next = add(next, 1);
        }
        long retainedBytes = retainedBytes(nextPending);
        if (nextPending.size() > maxBufferedMessages || retainedBytes > maxBufferedBytes) {
            throw new IllegalArgumentException("recovery buffer capacity exceeded");
        }
        ItchOrderBookAdapter candidate = adapter;
        if (!contiguous.isEmpty()) {
            candidate = adapter.copy();
            for (var message : contiguous) candidate.apply(message.decoded());
        }
        nextTracker.advanceTo(next);
        // Commit only after every framing, sequencing, capacity and domain check has succeeded.
        adapter = candidate;
        tracker = nextTracker;
        pending = nextPending;
        lastDisposition = disposition;
    }

    static ItchFeedHandler fromSnapshot(String session, long nextLiveSequence, int stockLocate,
                                       long priceUnitsPerTick, int maxMessages, long maxBytes,
                                       BookSnapshot snapshot) {
        var candidate = new ItchFeedHandler(session, nextLiveSequence, stockLocate, priceUnitsPerTick,
                maxMessages, maxBytes);
        candidate.adapter = ItchOrderBookAdapter.fromSnapshot(stockLocate, priceUnitsPerTick, snapshot);
        return candidate;
    }

    /**
     * First missing run only; large gaps are split into requests of at most 65534 messages.
     */
    public Optional<MoldUdp64Decoder.Request> reRequest() {
        return gap().map(gap -> {
            long distance = gap.lastSequence() - gap.firstSequence() + 1;
            int count = compare(distance, 65534) > 0 ? 65534 : (int) distance;
            return new MoldUdp64Decoder.Request(tracker.session(), gap.firstSequence(), count);
        });
    }

    public View view() {
        BookSnapshot l3 = adapter.snapshot();
        return new View(tracker.ended() ? State.ENDED : tracker.hasGap() ? State.RECOVERING : State.SYNCED,
                tracker.session(), tracker.firstSequence(), tracker.expectedSequence(), tracker.knownNext(),
                pending.size(), retainedBytes(pending), gap(), lastDisposition,
                l3, new L2Projection(l3).snapshot());
    }

    private Optional<Gap> gap() {
        if (!tracker.hasGap()) return Optional.empty();
        long endExclusive = pending.isEmpty() ? tracker.knownNext() : pending.firstKey();
        return Optional.of(new Gap(tracker.expectedSequence(), endExclusive - 1));
    }

    private static long retainedBytes(NavigableMap<Long, Buffered> messages) {
        long total = 0;
        for (var message : messages.values()) total += message.raw().length();
        return total;
    }
}
