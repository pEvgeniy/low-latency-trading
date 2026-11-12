package org.hft.experiments.itch;

import org.hft.experiments.orderbook.BookSnapshot;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

import static org.hft.experiments.itch.SessionSequenceTracker.add;
import static org.hft.experiments.itch.SessionSequenceTracker.compare;

/**
 * Single-owner functional lab: A/B arbitration, explicit session epochs and GLIMPSE-style bootstrap.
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

    private final MoldUdp64Decoder mold = new MoldUdp64Decoder();
    private final Itch50Decoder itch = new Itch50Decoder();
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
        start(session, firstLiveSequence);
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
        start(next, firstLiveSequence);
    }

    private void start(Session next, long firstLiveSequence) {
        session = Objects.requireNonNull(next);
        bootstrapTracker = new SessionSequenceTracker(next.id(), firstLiveSequence);
        history = new HashMap<>();
        bootstrapBytes = 0;
        state = State.BOOTSTRAPPING;
    }

    public void onFeed(Feed feed, ByteBuffer bytes) {
        if (state == State.FAILED) throw new IllegalStateException("new session/bootstrap required after failure");
        var wire = mold.decode(bytes);
        // Reject foreign/retired sessions without disturbing the current epoch, including after rollover.
        if (!wire.session().equals(session.feedSessions().get(Objects.requireNonNull(feed)))) {
            throw new IllegalArgumentException("feed session mismatch; equivalence must be explicit");
        }
        var packet = new MoldUdp64Decoder.Packet(session.id(), wire.firstSequence(), wire.count(), wire.messages());
        try {
            for (int i = 0; i < packet.messages().size(); i++) {
                var raw = packet.messages().get(i);
                itch.decode(raw.buffer());
                var old = history.get(add(packet.firstSequence(), i));
                if (old != null && !old.equals(raw)) throw new IllegalArgumentException("A/B payload conflict");
            }
            if (state == State.BOOTSTRAPPING) {
                var tracker = bootstrapTracker.copy();
                tracker.observe(packet);
                int count = history.size();
                long retained = bootstrapBytes;
                for (int i = 0; i < packet.messages().size(); i++) {
                    if (!history.containsKey(add(packet.firstSequence(), i))) {
                        count++;
                        retained += packet.messages().get(i).length();
                    }
                }
                if (count > maxMessages || retained > maxBytes)
                    throw new IllegalArgumentException("bootstrap buffer overflow");
                bootstrapTracker = tracker;
                bootstrapBytes = retained;
            } else {
                active.onPacket(packet);
                updateState();
            }
            for (int i = 0; i < packet.messages().size(); i++) {
                history.putIfAbsent(add(packet.firstSequence(), i), packet.messages().get(i));
            }
        } catch (RuntimeException failure) {
            state = State.FAILED;
            throw failure;
        }
    }

    /**
     * Snapshot and all retained live events commit once; a missing sequence is a failed bootstrap.
     */
    public void installSnapshot(BootstrapSnapshot snapshot) {
        if (state != State.BOOTSTRAPPING) throw new IllegalStateException("not bootstrapping");
        try {
            if (!session.id().equals(snapshot.session()) || session.stockLocate() != snapshot.stockLocate()
                    || session.priceUnitsPerTick() != snapshot.priceUnitsPerTick()) {
                throw new IllegalArgumentException("snapshot/session mapping mismatch");
            }
            long next = snapshot.nextLiveSequence();
            if (compare(next, bootstrapTracker.firstSequence()) < 0
                    || (bootstrapTracker.endNext().isPresent()
                    && compare(next, bootstrapTracker.endNext().getAsLong()) > 0)) {
                throw new IllegalArgumentException("snapshot outside available live interval");
            }
            var candidate = ItchFeedHandler.fromSnapshot(session.id(), next, session.stockLocate(),
                    session.priceUnitsPerTick(), maxMessages, maxBytes, snapshot.l3());
            var sorted = new TreeMap<Long, MoldUdp64Decoder.MessageBlock>(Long::compareUnsigned);
            sorted.putAll(history);
            for (var entry : sorted.tailMap(next, true).entrySet()) {
                candidate.onPacket(new MoldUdp64Decoder.Packet(session.id(), entry.getKey(), 1, List.of(entry.getValue())));
            }
            long horizon = compare(next, bootstrapTracker.knownNext()) > 0 ? next : bootstrapTracker.knownNext();
            candidate.onPacket(new MoldUdp64Decoder.Packet(session.id(), horizon,
                    bootstrapTracker.endNext().isPresent() ? MoldUdp64Decoder.END_OF_SESSION : 0, List.of()));
            if (candidate.view().state() == ItchFeedHandler.State.RECOVERING) {
                throw new IllegalArgumentException("required live sequence missing after snapshot");
            }
            active = candidate;
            bootstrapBytes = 0;
            updateState();
        } catch (RuntimeException failure) {
            state = State.FAILED;
            throw failure;
        }
    }

    private void updateState() {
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
