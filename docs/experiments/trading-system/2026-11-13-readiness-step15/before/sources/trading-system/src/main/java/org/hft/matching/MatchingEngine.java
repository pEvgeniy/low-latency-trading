package org.hft.matching;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;

import static org.hft.matching.MatchingOrder.Side;

/**
 * One-instrument, single-owner DAY limit matching. Resting-price executions; no hidden liquidity/STP.
 * Domain validation/overflow errors leave active state, IDs, counters and pending batches unchanged.
 * Active-book copy-on-commit plus deferred history insertion. No VM failure rollback.
 */
public final class MatchingEngine {
    private record RequestKey(String participant, String request) {
    }

    private static final class State {
        final NavigableMap<Long, PriceLevel> bids = new TreeMap<>(), asks = new TreeMap<>();
        final Map<Long, PriceLevel.Node> index = new HashMap<>();
        final Set<Long> usedIds;
        final Set<RequestKey> requests;
        // One-command overlay: positive IDs only; live committed states always have pendingNewId=0.
        long pendingNewId;
        long nextEvent = 1, nextTrade = 1, nextPriority = 1, nextBatch = 1;

        State() { this(new HashSet<>(), new HashSet<>()); }

        private State(Set<Long> usedIds, Set<RequestKey> requests) {
            this.usedIds = usedIds; this.requests = requests;
        }

        boolean hasUsedId(long id) { return (pendingNewId != 0 && id == pendingNewId) || usedIds.contains(id); }

        NavigableMap<Long, PriceLevel> levels(Side side) {
            return side == Side.BUY ? bids : asks;
        }

        State copy() {
            // History stays owner-internal and unchanged until commit; only active nodes/counters fork.
            var copy = new State(usedIds, requests);
            copy.nextEvent = nextEvent;
            copy.nextTrade = nextTrade;
            copy.nextPriority = nextPriority;
            copy.nextBatch = nextBatch;
            for (var map : List.of(bids, asks))
                for (var level : map.values()) {
                    var target = new PriceLevel(level.side, level.price);
                    for (var node = level.head; node != null; node = node.next) {
                        var cloned = new PriceLevel.Node(node.snapshot());
                        target.append(cloned);
                        copy.index.put(cloned.id, cloned);
                    }
                    copy.levels(level.side).put(level.price, target);
                }
            return copy;
        }

        long event() {
            long id = nextEvent;
            nextEvent = Math.incrementExact(nextEvent);
            return id;
        }

        long priority() {
            long id = nextPriority;
            nextPriority = Math.incrementExact(nextPriority);
            return id;
        }

        long trade() {
            long id = nextTrade;
            nextTrade = Math.incrementExact(nextTrade);
            return id;
        }
    }

    private final String symbol;
    private final int maxPendingBatches;
    private final AllocationPolicy allocationPolicy;
    private State state = new State();
    private final LinkedHashMap<Long, MatchResult> outbox = new LinkedHashMap<>();
    private boolean publishing, publicationFailed, applying;

    public MatchingEngine(String symbol, AllocationPolicy allocationPolicy) {
        this(symbol, 4096, allocationPolicy);
    }

    public MatchingEngine(String symbol, int maxPendingBatches, AllocationPolicy allocationPolicy) {
        MatchingOrder.text(symbol);
        if (maxPendingBatches < 1) throw new IllegalArgumentException("outbox capacity");
        this.symbol = symbol;
        this.maxPendingBatches = maxPendingBatches;
        this.allocationPolicy = Objects.requireNonNull(allocationPolicy);
    }

    public MatchResult apply(MatchingCommand command) {
        if (applying) throw new IllegalStateException("no reentrant matching command");
        applying = true;
        try {
            return applyCommand(command);
        } finally {
            applying = false;
        }
    }

    private MatchResult applyCommand(MatchingCommand command) {
        Objects.requireNonNull(command);
        if (publishing || publicationFailed)
            throw new IllegalStateException("publication retry required/no reentrant mutation");
        if (outbox.size() >= maxPendingBatches) throw new IllegalStateException("matching outbox full");
        var candidate = state.copy();
        var request = new RequestKey(command.participant(), command.requestId());
        if (candidate.requests.contains(request))
            throw new IllegalArgumentException("duplicate client request");
        var events = new ArrayList<MatchingEvent>();
        var affected = switch (command) {
            case MatchingCommand.NewOrder order -> acceptAndMatch(candidate, order, events);
            case MatchingCommand.CancelOrder cancel -> cancelActiveOrder(candidate, cancel, events);
            case MatchingCommand.ReplaceOrder replace -> replaceAndMatch(candidate, replace, events);
        };
        verify(candidate);
        return commitMatchingResult(candidate, command, request, affected, events);
    }

    private PriceLevel.Node acceptAndMatch(State candidate, MatchingCommand.NewOrder order, List<MatchingEvent> events) {
        if (candidate.hasUsedId(order.orderId()))
            throw new IllegalArgumentException("order ID already used in this engine epoch");
        candidate.pendingNewId = order.orderId();
        var accepted = new PriceLevel.Node(new MatchingOrder(order.orderId(), order.participant(), order.requestId(), order.requestId(),
                order.side(), order.priceTicks(), order.totalQuantity(), 0, order.totalQuantity(), candidate.priority()));
        events.add(new MatchingEvent.Accepted(candidate.event(), order, accepted.snapshot()));
        match(candidate, accepted, events);
        return accepted;
    }

    private PriceLevel.Node cancelActiveOrder(State candidate, MatchingCommand.CancelOrder cancel, List<MatchingEvent> events) {
        var order = requireActiveOrder(candidate, cancel);
        var before = order.snapshot();
        remove(candidate, order);
        order.remaining = 0;
        events.add(new MatchingEvent.Canceled(candidate.event(), cancel, before, order.snapshot()));
        return order;
    }

    private PriceLevel.Node replaceAndMatch(State candidate, MatchingCommand.ReplaceOrder replace, List<MatchingEvent> events) {
        var order = requireActiveOrder(candidate, replace);
        if (replace.totalQuantity() <= order.cum)
            throw new IllegalArgumentException("replacement total must exceed known CumQty; full cancel uses Cancel");
        var before = order.snapshot();
        boolean retainsPriority = replace.priceTicks() == order.price && replace.totalQuantity() <= order.total;
        if (retainsPriority) order.level.total -= order.total - replace.totalQuantity();
        else {
            remove(candidate, order);
            order.priority = candidate.priority();
        }
        order.price = replace.priceTicks();
        order.total = replace.totalQuantity();
        order.remaining = order.total - order.cum;
        order.client = replace.requestId();
        events.add(new MatchingEvent.Replaced(candidate.event(), replace, before, order.snapshot(), retainsPriority));
        if (!retainsPriority) match(candidate, order, events);
        return order;
    }

    private MatchResult commitMatchingResult(State candidate, MatchingCommand command, RequestKey request, PriceLevel.Node affected,
                                            List<MatchingEvent> events) {
        long batchId = candidate.nextBatch;
        candidate.nextBatch = Math.incrementExact(candidate.nextBatch);
        var result = new MatchResult(batchId, symbol, command, affected.snapshot(), events);
        // All validation, checked arithmetic, policy callbacks and result construction precede publication.
        // Shared sets never escape; String/Long keys have no user callbacks. VM failures are excluded.
        if (candidate.pendingNewId != 0) candidate.usedIds.add(candidate.pendingNewId);
        candidate.requests.add(request);
        candidate.pendingNewId = 0;
        state = candidate;
        outbox.put(batchId, result);
        return result;
    }

    private static PriceLevel.Node requireActiveOrder(State state, MatchingCommand command) {
        var node = state.index.get(command.orderId());
        if (node == null) throw new NoSuchElementException("unknown active order ID");
        if (!node.participant.equals(command.participant()))
            throw new IllegalArgumentException("order belongs to another participant");
        return node;
    }

    private void match(State state, PriceLevel.Node incoming, List<MatchingEvent> events) {
        var opposite = state.levels(incoming.side == Side.BUY ? Side.SELL : Side.BUY);
        while (incoming.remaining > 0 && !opposite.isEmpty()) {
            var level = incoming.side == Side.BUY ? opposite.firstEntry().getValue() : opposite.lastEntry().getValue();
            if (incoming.side == Side.BUY ? incoming.price < level.price : incoming.price > level.price) break;
            var source = snapshot(level);
            var plan = Objects.requireNonNull(allocationPolicy.allocate(source, incoming.remaining));
            validatePlan(source, Math.min(incoming.remaining, level.total), plan);
            for (var allocation : plan.allocations()) {
                long quantity = allocation.quantity();
                if (quantity == 0) continue;
                var resting = state.index.get(allocation.orderId());
                incoming.remaining -= quantity;
                incoming.cum = Math.addExact(incoming.cum, quantity);
                resting.remaining -= quantity;
                resting.cum = Math.addExact(resting.cum, quantity);
                level.total -= quantity;
                var trade = new Trade(state.trade(), resting.id, incoming.id, incoming.side, quantity, resting.price);
                events.add(new MatchingEvent.Traded(state.event(), trade, resting.snapshot(), incoming.snapshot()));
                if (resting.remaining == 0) {
                    level.unlink(resting);
                    state.index.remove(resting.id);
                }
            }
            if (level.head == null) opposite.remove(level.price);
        }
        if (incoming.remaining > 0) {
            var own = state.levels(incoming.side);
            var level = own.computeIfAbsent(incoming.price, price -> new PriceLevel(incoming.side, price));
            level.append(incoming);
            state.index.put(incoming.id, incoming);
            events.add(new MatchingEvent.Rested(state.event(), incoming.snapshot()));
        }
    }

    private static void validatePlan(MatchingEngineSnapshot.Level source, long match, AllocationResult plan) {
        if (plan.allocations().size() != source.orders().size())
            throw new IllegalArgumentException("allocation membership");
        long sum = 0;
        for (int i = 0; i < source.orders().size(); i++) {
            var order = source.orders().get(i);
            var allocation = plan.allocations().get(i);
            if (allocation.orderId() != order.orderId() || allocation.quantity() > order.remainingQuantity())
                throw new IllegalArgumentException("allocation membership/order/cap");
            sum = Math.addExact(sum, allocation.quantity());
        }
        if (sum != match) throw new IllegalArgumentException("allocation must conserve matched quantity");
    }

    private static void remove(State state, PriceLevel.Node node) {
        var level = node.level;
        level.total -= node.remaining;
        level.unlink(node);
        state.index.remove(node.id);
        if (level.head == null) state.levels(level.side).remove(level.price);
    }

    public MatchingEngineSnapshot snapshot() {
        return new MatchingEngineSnapshot(symbol, snapshot(state.bids.descendingMap()), snapshot(state.asks));
    }

    private static List<MatchingEngineSnapshot.Level> snapshot(NavigableMap<Long, PriceLevel> levels) {
        var result = new ArrayList<MatchingEngineSnapshot.Level>();
        for (var level : levels.values()) {
            result.add(snapshot(level));
        }
        return List.copyOf(result);
    }

    private static MatchingEngineSnapshot.Level snapshot(PriceLevel level) {
        var orders = new ArrayList<MatchingOrder>();
        for (var node = level.head; node != null; node = node.next) orders.add(node.snapshot());
        return new MatchingEngineSnapshot.Level(level.price, level.total, orders);
    }

    public List<MatchResult> pendingResults() {
        return List.copyOf(outbox.values());
    }

    public boolean publicationFailed() {
        return publicationFailed;
    }

    /**
     * A sink may partially deliver then throw. Keep the SAME batch and block commands until the outbox is drained.
     */
    public boolean publishNext(Consumer<MatchResult> sink) {
        Objects.requireNonNull(sink);
        if (publishing || applying) throw new IllegalStateException("reentrant publication");
        if (outbox.isEmpty()) return false;
        var result = outbox.firstEntry().getValue();
        publishing = true;
        try {
            sink.accept(result);
            outbox.remove(result.batchId());
            if (outbox.isEmpty()) publicationFailed = false;
            return true;
        } catch (RuntimeException failure) {
            publicationFailed = true;
            throw failure;
        } finally {
            publishing = false;
        }
    }

    public void assertInvariants() {
        verify(state);
    }

    private static void verify(State state) {
        var seen = new HashSet<Long>();
        for (var side : Side.values())
            for (var level : state.levels(side).values()) {
                if (level.head == null || level.tail == null || level.head.previous != null || level.tail.next != null)
                    throw new IllegalStateException("empty/broken level");
                long total = 0, lastPriority = 0;
                PriceLevel.Node previous = null;
                for (var node = level.head; node != null; node = node.next) {
                    if (!seen.add(node.id) || node.previous != previous || node.level != level || state.index.get(node.id) != node
                            || node.side != side || node.price != level.price || node.remaining <= 0 || node.remaining != node.total - node.cum
                            || node.priority <= lastPriority || !state.hasUsedId(node.id))
                        throw new IllegalStateException("index/FIFO/order invariant");
                    total = Math.addExact(total, node.remaining);
                    previous = node;
                    lastPriority = node.priority;
                }
                if (previous != level.tail || total != level.total)
                    throw new IllegalStateException("level aggregate/tail");
            }
        if (seen.size() != state.index.size()) throw new IllegalStateException("orphan index nodes");
        if (!state.bids.isEmpty() && !state.asks.isEmpty() && state.bids.lastKey() >= state.asks.firstKey())
            throw new IllegalStateException("crossed resting book");
    }
}
