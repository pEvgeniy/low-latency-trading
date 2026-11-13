package org.hft.marketdata.itch;

import org.hft.orderbook.BookSnapshot;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

import static org.hft.marketdata.itch.SessionSequenceTracker.add;
import static org.hft.marketdata.itch.SessionSequenceTracker.compare;

/**
 * Single-owner receiver: A/B arbitration, explicit session epochs and GLIMPSE-style bootstrap.
 * Uses the existing decoder, tracker and transactional recovery handler; no transport or timers.
 * Exact conflict detection retains received payload history until the next session (O(session bytes)).
 * Bootstrap live storage is separately bounded by distinct message count and raw bytes.
 */
public final class ItchSessionReceiver {
    public enum Feed {A, B}

    public enum State {BOOTSTRAPPING, LIVE, RECOVERING, ENDED, FAILED}

    /**
     * Explicit aliases assert identical sequences, payloads and end horizon, not merely similar books.
     */
    public record Session(String id, int stockLocate, long priceUnitsPerTick, Map<Feed, String> feedSessions) {
        public Session(String id, int stockLocate, long priceUnitsPerTick) {
            this(id, stockLocate, priceUnitsPerTick, Map.of(Feed.A, id, Feed.B, id));
        }

        public Session {
            MoldUdp64Decoder.requireSession(id);
            if (stockLocate <= 0 || stockLocate > 0xffff || priceUnitsPerTick <= 0) {
                throw new IllegalArgumentException("instrument mapping");
            }
            feedSessions = Map.copyOf(feedSessions);
            if (feedSessions.size() != Feed.values().length) throw new IllegalArgumentException("both feeds required");
            feedSessions.values().forEach(MoldUdp64Decoder::requireSession);
        }
    }

    /**
     * nextLiveSequence is the FIRST event NOT included in l3. Mapping belongs to this session.
     */
    public record BootstrapSnapshot(String session, int stockLocate, long priceUnitsPerTick,
                                    long nextLiveSequence, BookSnapshot l3) {
        public BootstrapSnapshot {
            MoldUdp64Decoder.requireSession(session);
            Objects.requireNonNull(l3);
        }
    }

    public record View(State state, String receivingSession, Optional<String> activeSession,
                       boolean tradingReady, int bootstrapMessages, long bootstrapBytes,
                       Optional<ItchFeedHandler.View> active) {
    }

    private final MoldUdp64Decoder moldDecoder = new MoldUdp64Decoder();
    private final Itch50Decoder itchDecoder = new Itch50Decoder();
    private final int maxMessages;
    private final long maxBytes;
    private final Set<String> retiredIds = new HashSet<>();
    private Session session;
    private SessionSequenceTracker bootstrapTracker;
    private Map<Long, MoldUdp64Decoder.MessageBlock> history = new HashMap<>();
    private long bootstrapBytes;
    private ItchFeedHandler active;
    private State state;

    public ItchSessionReceiver(Session session, long firstLiveSequence, int maxMessages, long maxBytes) {
        if (maxMessages < 0 || maxBytes < 0) throw new IllegalArgumentException("buffer limits");
        this.maxMessages = maxMessages;
        this.maxBytes = maxBytes;
        startBootstrapEpoch(session, firstLiveSequence);
    }

    /**
     * New epoch only through explicit bootstrap; old active book stays visible but is not usable.
     */
    public void beginSession(Session next, long firstLiveSequence) {
        if (state != State.ENDED && state != State.FAILED) throw new IllegalStateException("session still open");
        Objects.requireNonNull(next);
        var oldIds = new HashSet<>(session.feedSessions().values());
        oldIds.add(session.id());
        if (retiredIds.contains(next.id()) || oldIds.contains(next.id())
                || next.feedSessions().values().stream().anyMatch(id -> retiredIds.contains(id) || oldIds.contains(id))) {
            throw new IllegalArgumentException("session IDs must identify a new epoch");
        }
        retiredIds.addAll(oldIds);
        startBootstrapEpoch(next, firstLiveSequence);
    }

    private void startBootstrapEpoch(Session next, long firstLiveSequence) {
        session = Objects.requireNonNull(next);
        bootstrapTracker = new SessionSequenceTracker(next.id(), firstLiveSequence);
        history = new HashMap<>();
        bootstrapBytes = 0;
        state = State.BOOTSTRAPPING;
    }

    public void onFeed(Feed feed, ByteBuffer bytes) {
        if (state == State.FAILED) throw new IllegalStateException("new session/bootstrap required after failure");
        // Framing/session rejection must not fail the current epoch.
        var packet = decodeConfiguredFeedPacket(feed, bytes);
        try {
            validatePayloadsAgainstHistory(packet);
            if (state == State.BOOTSTRAPPING) retainBootstrapPacket(packet);
            else applyToActiveSession(packet);
            rememberReceivedMessages(packet);
        } catch (RuntimeException failure) {
            state = State.FAILED;
            throw failure;
        }
    }

    private MoldUdp64Decoder.Packet decodeConfiguredFeedPacket(Feed feed, ByteBuffer bytes) {
        var wire = moldDecoder.decode(bytes);
        // Reject foreign/retired sessions without disturbing the current epoch, including after rollover.
        if (!wire.session().equals(session.feedSessions().get(Objects.requireNonNull(feed)))) {
            throw new IllegalArgumentException("feed session mismatch; equivalence must be explicit");
        }
        return new MoldUdp64Decoder.Packet(session.id(), wire.firstSequence(), wire.count(), wire.messages());
    }

    private void validatePayloadsAgainstHistory(MoldUdp64Decoder.Packet packet) {
        for (int i = 0; i < packet.messages().size(); i++) {
            var message = packet.messages().get(i);
            itchDecoder.decode(message.buffer());
            var previous = history.get(add(packet.firstSequence(), i));
            if (previous != null && !previous.equals(message)) throw new IllegalArgumentException("A/B payload conflict");
        }
    }

    private void retainBootstrapPacket(MoldUdp64Decoder.Packet packet) {
        var candidateTracker = bootstrapTracker.copy();
        candidateTracker.observe(packet);
        int retainedMessages = history.size();
        long retainedBytes = bootstrapBytes;
        for (int i = 0; i < packet.messages().size(); i++) {
            if (!history.containsKey(add(packet.firstSequence(), i))) {
                retainedMessages++;
                retainedBytes += packet.messages().get(i).length();
            }
        }
        if (retainedMessages > maxMessages || retainedBytes > maxBytes)
            throw new IllegalArgumentException("bootstrap buffer overflow");
        bootstrapTracker = candidateTracker;
        bootstrapBytes = retainedBytes;
    }

    private void applyToActiveSession(MoldUdp64Decoder.Packet packet) {
        active.onPacket(packet);
        updateStateFromActiveHandler();
    }

    private void rememberReceivedMessages(MoldUdp64Decoder.Packet packet) {
        for (int i = 0; i < packet.messages().size(); i++) {
            history.putIfAbsent(add(packet.firstSequence(), i), packet.messages().get(i));
        }
    }

    /**
     * Snapshot and all retained live events commit once; a missing sequence is a failed bootstrap.
     */
    public void installSnapshot(BootstrapSnapshot snapshot) {
        if (state != State.BOOTSTRAPPING) throw new IllegalStateException("not bootstrapping");
        try {
            validateSnapshotMapping(snapshot);
            validateSnapshotSequence(snapshot.nextLiveSequence());
            var candidate = rebuildSnapshotWithRetainedMessages(snapshot);
            active = candidate;
            bootstrapBytes = 0;
            updateStateFromActiveHandler();
        } catch (RuntimeException failure) {
            state = State.FAILED;
            throw failure;
        }
    }

    private void validateSnapshotMapping(BootstrapSnapshot snapshot) {
        if (!session.id().equals(snapshot.session()) || session.stockLocate() != snapshot.stockLocate()
                || session.priceUnitsPerTick() != snapshot.priceUnitsPerTick()) {
            throw new IllegalArgumentException("snapshot/session mapping mismatch");
        }
    }

    private void validateSnapshotSequence(long nextLiveSequence) {
        if (compare(nextLiveSequence, bootstrapTracker.firstSequence()) < 0
                || (bootstrapTracker.endNext().isPresent()
                && compare(nextLiveSequence, bootstrapTracker.endNext().getAsLong()) > 0)) {
            throw new IllegalArgumentException("snapshot outside available live interval");
        }
    }

    private ItchFeedHandler rebuildSnapshotWithRetainedMessages(BootstrapSnapshot snapshot) {
        long next = snapshot.nextLiveSequence();
        var candidate = ItchFeedHandler.fromSnapshot(session.id(), next, session.stockLocate(),
                session.priceUnitsPerTick(), maxMessages, maxBytes, snapshot.l3());
        replayRetainedMessages(candidate, next);
        observeBootstrapHorizon(candidate, next);
        if (candidate.view().state() == ItchFeedHandler.State.RECOVERING)
            throw new IllegalArgumentException("required live sequence missing after snapshot");
        return candidate;
    }

    private void replayRetainedMessages(ItchFeedHandler candidate, long nextLiveSequence) {
        var orderedMessages = new TreeMap<Long, MoldUdp64Decoder.MessageBlock>(Long::compareUnsigned);
        orderedMessages.putAll(history);
        for (var entry : orderedMessages.tailMap(nextLiveSequence, true).entrySet()) {
            candidate.onPacket(new MoldUdp64Decoder.Packet(session.id(), entry.getKey(), 1, List.of(entry.getValue())));
        }
    }

    private void observeBootstrapHorizon(ItchFeedHandler candidate, long nextLiveSequence) {
        long horizon = compare(nextLiveSequence, bootstrapTracker.knownNext()) > 0 ? nextLiveSequence : bootstrapTracker.knownNext();
        int messageCount = bootstrapTracker.endNext().isPresent() ? MoldUdp64Decoder.END_OF_SESSION : 0;
        candidate.onPacket(new MoldUdp64Decoder.Packet(session.id(), horizon, messageCount, List.of()));
    }

    private void updateStateFromActiveHandler() {
        state = switch (active.view().state()) {
            case SYNCED -> State.LIVE;
            case RECOVERING -> State.RECOVERING;
            case ENDED -> State.ENDED;
        };
    }

    /**
     * Existing recovery request path; responses are supplied via onFeed using a configured session.
     */
    public Optional<MoldUdp64Decoder.Request> reRequest() {
        return state == State.RECOVERING ? active.reRequest() : Optional.empty();
    }

    public View view() {
        return new View(state, session.id(), active == null ? Optional.empty() : Optional.of(active.view().session()),
                state == State.LIVE, state == State.BOOTSTRAPPING ? history.size() : 0, bootstrapBytes,
                Optional.ofNullable(active).map(ItchFeedHandler::view));
    }
}
