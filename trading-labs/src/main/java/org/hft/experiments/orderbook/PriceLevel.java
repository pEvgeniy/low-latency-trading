package org.hft.experiments.orderbook;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;

/**
 * Internal, single-writer FIFO level. Not thread-safe.
 * Lookup, reduce and remove have expected O(1) cost; add is amortized expected O(1).
 * FIFO snapshots cost O(n) time and space.
 * Exchange event semantics and book-wide ID uniqueness belong to OrderBook.
 */
final class PriceLevel {
    private final Side side;
    private final long priceTicks;
    private final LinkedHashMap<Long, Order> orders = new LinkedHashMap<>();
    private long totalQuantity;

    PriceLevel(Side side, long priceTicks) {
        this.side = Objects.requireNonNull(side, "side");
        if (priceTicks <= 0) {
            throw new IllegalArgumentException("priceTicks must be positive");
        }
        this.priceTicks = priceTicks;
    }

    Side side() {
        return side;
    }

    long priceTicks() {
        return priceTicks;
    }

    long totalQuantity() {
        return totalQuantity;
    }

    boolean isEmpty() {
        return orders.isEmpty();
    }

    /** Returns absence for an unknown ID. Does not change FIFO order. */
    Optional<Order> find(long orderId) {
        return Optional.ofNullable(orders.get(orderId));
    }

    /** Returns a detached, unmodifiable FIFO snapshot of immutable orders. */
    List<Order> orders() {
        return List.copyOf(orders.values());
    }

    /**
     * Appends an order. Null, invalid ID, mismatched level or duplicate ID is rejected.
     * Aggregate overflow throws ArithmeticException before any state change.
     */
    void add(Order order) {
        Objects.requireNonNull(order, "order");
        if (order.side() != side || order.priceTicks() != priceTicks) {
            throw new IllegalArgumentException("order must match level side and price");
        }
        if (orders.containsKey(order.orderId())) {
            throw new IllegalArgumentException("duplicate orderId: " + order.orderId());
        }
        long updatedTotal = Math.addExact(totalQuantity, order.remainingQuantity());
        orders.put(order.orderId(), order);
        totalQuantity = updatedTotal;
    }

    /**
     * Subtracts a positive amount at most equal to the remaining quantity.
     * A full reduction removes the order; a partial reduction preserves its position.
     * Invalid amounts throw IllegalArgumentException; unknown IDs throw NoSuchElementException.
     * The caller decides which reductions are permitted for a particular exchange event.
     */
    void reduce(long orderId, long quantity) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("quantity must be positive");
        }
        Order order = requireOrder(orderId);
        if (quantity > order.remainingQuantity()) {
            throw new IllegalArgumentException("quantity exceeds remainingQuantity");
        }
        long remaining = order.remainingQuantity() - quantity;
        if (remaining == 0) {
            orders.remove(orderId);
        } else {
            Order updated = new Order(orderId, side, priceTicks, remaining);
            // In insertion-order LinkedHashMap, replacing a value preserves its position.
            orders.put(orderId, updated);
        }
        totalQuantity -= quantity;
    }

    /** Removes and returns the order; an unknown ID throws NoSuchElementException. */
    Order remove(long orderId) {
        Order order = requireOrder(orderId);
        orders.remove(orderId);
        totalQuantity -= order.remainingQuantity();
        return order;
    }

    private Order requireOrder(long orderId) {
        Order order = orders.get(orderId);
        if (order == null) {
            throw new NoSuchElementException("unknown orderId: " + orderId);
        }
        return order;
    }
}
