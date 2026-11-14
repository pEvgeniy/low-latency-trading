package org.hft.experiments.orderbook;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class OrderTest {

    @ParameterizedTest
    @EnumSource(Side.class)
    void preservesValidComponents(Side side) {
        Order order = new Order(42, side, 10_000, 7);

        assertEquals(42L, order.orderId());
        assertEquals(side, order.side());
        assertEquals(10_000L, order.priceTicks());
        assertEquals(7L, order.remainingQuantity());
    }

    @Test
    void rejectsNullSide() {
        assertThrows(NullPointerException.class, () -> new Order(1, null, 1, 1));
    }

    @ParameterizedTest
    @ValueSource(longs = {Long.MIN_VALUE, -1, 0})
    void rejectsNonPositivePrice(long priceTicks) {
        assertThrows(IllegalArgumentException.class,
                () -> new Order(1, Side.BUY, priceTicks, 1));
    }

    @ParameterizedTest
    @ValueSource(longs = {Long.MIN_VALUE, -1, 0})
    void rejectsNonPositiveRemainingQuantity(long remainingQuantity) {
        assertThrows(IllegalArgumentException.class,
                () -> new Order(1, Side.SELL, 1, remainingQuantity));
    }

    @ParameterizedTest
    @ValueSource(longs = {1, Long.MAX_VALUE})
    void acceptsPositivePriceAndQuantityBoundaries(long value) {
        Order order = new Order(1, Side.BUY, value, value);

        assertEquals(value, order.priceTicks());
        assertEquals(value, order.remainingQuantity());
    }

    @ParameterizedTest
    @ValueSource(longs = {1, Long.MAX_VALUE})
    void acceptsPositiveOrderIdBoundaries(long orderId) {
        assertEquals(orderId, new Order(orderId, Side.BUY, 1, 1).orderId());
    }

    @ParameterizedTest
    @ValueSource(longs = {Long.MIN_VALUE, -1, 0})
    void rejectsNonPositiveOrderId(long orderId) {
        assertThrows(IllegalArgumentException.class,
                () -> new Order(orderId, Side.BUY, 1, 1));
    }
}
