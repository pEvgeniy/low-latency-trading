package org.hft.experiments.orderbook;

import java.util.Objects;

/**
 * Immutable visible order for one instrument.
 * IDs are positive; active ID uniqueness is enforced by the book.
 */
public record Order(long orderId, Side side, long priceTicks, long remainingQuantity) {

    /**
     * @throws NullPointerException if side is null
     * @throws IllegalArgumentException if ID, price or remaining quantity is not positive
     */
    public Order {
        Objects.requireNonNull(side, "side");
        if (orderId <= 0) {
            throw new IllegalArgumentException("orderId must be positive");
        }
        if (priceTicks <= 0) {
            throw new IllegalArgumentException("priceTicks must be positive");
        }
        if (remainingQuantity <= 0) {
            throw new IllegalArgumentException("remainingQuantity must be positive");
        }
    }
}
