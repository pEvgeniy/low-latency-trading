package org.hft.orders;

import java.math.BigDecimal;
import java.util.Objects;

/** Shared own-order value invariants used by the model and protocol adapters. No state or transport. */
public final class OrderValidation {
    private OrderValidation() { }

    public static String identifier(String value) {
        Objects.requireNonNull(value);
        if (value.isBlank() || value.chars().anyMatch(c -> c < 33 || c > 126 || c == '|' || c == '=')) {
            throw new IllegalArgumentException("invalid identifier");
        }
        return value;
    }

    public static BigDecimal decimal(BigDecimal value) { return Objects.requireNonNull(value).stripTrailingZeros(); }
    public static BigDecimal positivePrice(BigDecimal value) {
        var result = decimal(value);
        if (result.signum() <= 0) throw new IllegalArgumentException("price must be positive");
        return result;
    }
}
