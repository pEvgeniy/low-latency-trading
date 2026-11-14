package org.hft.orderbook;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.List;
import java.util.NavigableMap;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.TreeMap;
import java.util.ArrayList;
import java.util.HexFormat;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Aggregate root reconstructing one instrument's public L3 book. All access is single-threaded.
 * No matching is performed, including for locked/crossed books.
 * Validation errors leave orders, FIFO, levels and the global ID index unchanged.
 * Null arguments throw NullPointerException; invalid values or duplicate active IDs throw
 * IllegalArgumentException; unknown mutation IDs throw NoSuchElementException;
 * aggregate overflow throws ArithmeticException. VM/resource failures are not transactional.
 *
 * ID lookup: expected O(1). Mutations: O(log P) including level-map access, where P is
 * the number of price levels on the affected side. Best prices: O(log P).
 */
public final class OrderBook {
    private final NavigableMap<Long, PriceLevel> bids = new TreeMap<>();
    private final NavigableMap<Long, PriceLevel> asks = new TreeMap<>();
    private final Long2ObjectMap<PriceLevel> levelsByOrderId = new Long2ObjectOpenHashMap<>();

    /** The only public mutation entry point. Applies an external event to its specified ID. */
    public void apply(BookEvent event) {
        Objects.requireNonNull(event, "event");
        switch (event) {
            case BookEvent.Add add -> add(new Order(add.orderId(), add.side(), add.priceTicks(), add.quantity()));
            case BookEvent.Execute execute -> execute(execute.orderId(), execute.quantity());
            case BookEvent.CancelPartial cancel -> cancelPartial(cancel.orderId(), cancel.quantity());
            case BookEvent.Delete delete -> remove(delete.orderId());
            case BookEvent.Replace replace -> replace(
                    replace.oldId(), replace.newId(), replace.priceTicks(), replace.quantity());
        }
    }

    private void add(Order order) {
        Objects.requireNonNull(order, "order");
        requireFreeId(order.orderId());
        NavigableMap<Long, PriceLevel> sideLevels = levels(order.side());
        PriceLevel level = sideLevels.get(order.priceTicks());
        if (level == null) {
            level = new PriceLevel(order.side(), order.priceTicks());
        }
        // Level validation (including overflow) completes before publishing index entries.
        level.add(order);
        sideLevels.put(order.priceTicks(), level);
        levelsByOrderId.put(order.orderId(), level);
    }

    /** Unknown IDs, including non-positive IDs, return absence. */
    public Optional<Order> find(long orderId) {
        PriceLevel level = levelsByOrderId.get(orderId);
        return level == null ? Optional.empty() : level.find(orderId);
    }

    /** Deletes an order and its level if it becomes empty. Removed IDs may be reused. */
    private Order remove(long orderId) {
        PriceLevel level = requireLevel(orderId);
        Order removed = level.remove(orderId);
        levelsByOrderId.remove(orderId);
        removeIfEmpty(level);
        return removed;
    }

    /** Subtracts 0 < quantity <= remaining; full execution removes the order. */
    private void execute(long orderId, long quantity) {
        PriceLevel level = requireLevel(orderId);
        level.reduce(orderId, quantity);
        if (level.find(orderId).isEmpty()) {
            levelsByOrderId.remove(orderId);
            removeIfEmpty(level);
        }
    }

    /** Subtracts 0 < quantity < remaining; a full cancellation must use DELETE. */
    private void cancelPartial(long orderId, long quantity) {
        PriceLevel level = requireLevel(orderId);
        Order order = level.find(orderId).orElseThrow();
        if (quantity <= 0 || quantity >= order.remainingQuantity()) {
            throw new IllegalArgumentException("partial cancellation must be positive and less than remainingQuantity");
        }
        level.reduce(orderId, quantity);
    }

    /**
     * Preserves side, replaces the ID and appends at the target level's tail, even on the
     * same price. All validation and final target-volume arithmetic precede removal.
     */
    private void replace(long oldOrderId, long newOrderId, long priceTicks, long quantity) {
        PriceLevel oldLevel = requireLevel(oldOrderId);
        Order old = oldLevel.find(oldOrderId).orElseThrow();
        Order replacement = new Order(newOrderId, old.side(), priceTicks, quantity);
        requireFreeId(newOrderId); // Also rejects same-ID replacement.
        PriceLevel target = levels(old.side()).get(priceTicks);
        long targetQuantity = target == null ? 0 : target.totalQuantity();
        if (target == oldLevel) {
            targetQuantity -= old.remainingQuantity();
        }
        Math.addExact(targetQuantity, quantity);

        // With all domain checks complete, these operations cannot fail validation.
        remove(oldOrderId);
        add(replacement);
    }

    /** Maximum BUY price or absence for an empty side. */
    public OptionalLong bestBid() {
        return bids.isEmpty() ? OptionalLong.empty() : OptionalLong.of(bids.lastKey());
    }

    /** Minimum SELL price or absence for an empty side. */
    public OptionalLong bestAsk() {
        return asks.isEmpty() ? OptionalLong.empty() : OptionalLong.of(asks.firstKey());
    }

    /** Returns zero for a missing level. Lookup costs O(log P). */
    public long levelQuantity(Side side, long priceTicks) {
        PriceLevel level = queryLevel(side, priceTicks);
        return level == null ? 0 : level.totalQuantity();
    }

    /** Detached immutable FIFO snapshot of one level; O(log P + n) time, O(n) space. */
    public List<Order> orders(Side side, long priceTicks) {
        PriceLevel level = queryLevel(side, priceTicks);
        return level == null ? List.of() : level.orders();
    }

    /**
     * Up to depth price levels per side, best price first, including FIFO orders and totals.
     * Zero depth returns an empty snapshot; negative depth throws IllegalArgumentException.
     * Detached and immutable. O(log P + L + N) time and O(L + N) space for selected
     * levels/orders; zero depth takes O(1).
     */
    public BookSnapshot snapshot(int depth) {
        if (depth < 0) {
            throw new IllegalArgumentException("depth must not be negative");
        }
        return new BookSnapshot(snapshotLevels(bids.descendingMap(), depth), snapshotLevels(asks, depth));
    }

    /**
     * SHA-256 (lowercase hex) of the full canonical L3 state, including FIFO and totals.
     * Format v1: big-endian 64-bit integers: version=1, then BUY tag=1 and SELL tag=2.
     * Each side: tag, level count; each level: price, total, order count;
     * each order: ID, side tag, price, remaining quantity. Prices are best-first.
     * O(P + N) time/space via a full snapshot; diagnostic, not a hot-path operation.
     * Hash equality is a replay check, not a substitute for exact state comparison.
     */
        public String checksum() {
        BookSnapshot state = snapshot(Integer.MAX_VALUE);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            hashLong(digest, 1); // Canonical format version.
            hashSide(digest, 1, state.bids());
            hashSide(digest, 2, state.asks());
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required by the Java runtime", exception);
        }
    }

    private PriceLevel queryLevel(Side side, long priceTicks) {
        NavigableMap<Long, PriceLevel> sideLevels = levels(side);
        if (priceTicks <= 0) {
            throw new IllegalArgumentException("priceTicks must be positive");
        }
        return sideLevels.get(priceTicks);
    }

    private NavigableMap<Long, PriceLevel> levels(Side side) {
        return switch (Objects.requireNonNull(side, "side")) {
            case BUY -> bids;
            case SELL -> asks;
        };
    }

    private PriceLevel requireLevel(long orderId) {
        PriceLevel level = levelsByOrderId.get(orderId);
        if (level == null) {
            throw new NoSuchElementException("unknown orderId: " + orderId);
        }
        return level;
    }

    private void requireFreeId(long orderId) {
        if (levelsByOrderId.containsKey(orderId)) {
            throw new IllegalArgumentException("duplicate active orderId: " + orderId);
        }
    }

    private void removeIfEmpty(PriceLevel level) {
        if (level.isEmpty()) {
            levels(level.side()).remove(level.priceTicks());
        }
    }

    private static List<BookSnapshot.Level> snapshotLevels(NavigableMap<Long, PriceLevel> levels, int depth) {
        List<BookSnapshot.Level> result = new ArrayList<>();
        if (depth == 0) {
            return result;
        }
        for (PriceLevel level : levels.values()) {
            result.add(new BookSnapshot.Level(level.priceTicks(), level.totalQuantity(), level.orders()));
            if (result.size() == depth) {
                break;
            }
        }
        return result;
    }

    private static void hashSide(MessageDigest digest, long sideTag, List<BookSnapshot.Level> levels) {
        hashLong(digest, sideTag);
        hashLong(digest, levels.size());
        for (BookSnapshot.Level level : levels) {
            hashLong(digest, level.priceTicks());
            hashLong(digest, level.totalQuantity());
            hashLong(digest, level.orders().size());
            for (Order order : level.orders()) {
                hashLong(digest, order.orderId());
                hashLong(digest, order.side() == Side.BUY ? 1 : 2);
                hashLong(digest, order.priceTicks());
                hashLong(digest, order.remainingQuantity());
            }
        }
    }

    private static void hashLong(MessageDigest digest, long value) {
        for (int shift = 56; shift >= 0; shift -= 8) {
            digest.update((byte) (value >>> shift));
        }
    }
}
