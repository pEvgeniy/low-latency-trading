package org.hft.experiments.matching;

import java.util.Objects;

/** Detached matching-context state. Price is an integer tick; quantity is whole shares. */
public record MatchingOrder(long orderId, String participant, String rootRequestId, String clientRequestId,
                            Side side, long priceTicks, long totalQuantity, long cumQuantity,
                            long remainingQuantity, long priority) {
    public enum Side { BUY, SELL }
    public MatchingOrder {
        if (orderId <= 0 || priceTicks <= 0 || totalQuantity <= 0 || cumQuantity < 0 || cumQuantity > totalQuantity
                || remainingQuantity < 0 || remainingQuantity > totalQuantity - cumQuantity || priority <= 0) {
            throw new IllegalArgumentException("matching order invariants");
        }
        text(participant); text(rootRequestId); text(clientRequestId); Objects.requireNonNull(side);
    }
    static void text(String value) {
        Objects.requireNonNull(value);
        if (value.isBlank() || value.chars().anyMatch(c -> c < 33 || c > 126 || c == '=' || c == '|')) {
            throw new IllegalArgumentException("invalid matching identifier");
        }
    }
}
