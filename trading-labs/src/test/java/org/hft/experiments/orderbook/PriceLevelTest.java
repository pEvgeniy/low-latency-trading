package org.hft.experiments.orderbook;

import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Random;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class PriceLevelTest {
    private final PriceLevel level = new PriceLevel(Side.BUY, 100);

    @Test
    void startsEmpty() {
        assertEquals(Side.BUY, level.side());
        assertEquals(100, level.priceTicks());
        assertState(List.of());
        assertTrue(level.find(1).isEmpty());
    }

    @Test
    void rejectsNullSide() {
        assertThrows(NullPointerException.class, () -> new PriceLevel(null, 100));
    }

    @ParameterizedTest
    @ValueSource(longs = {Long.MIN_VALUE, -1, 0})
    void rejectsInvalidPrice(long price) {
        assertThrows(IllegalArgumentException.class, () -> new PriceLevel(Side.BUY, price));
    }

    @ParameterizedTest
    @EnumSource(Side.class)
    void addsInFifoOrderForEitherSide(Side side) {
        PriceLevel candidate = new PriceLevel(side, Long.MAX_VALUE);
        Order first = new Order(3, side, Long.MAX_VALUE, 5);
        Order second = new Order(1, side, Long.MAX_VALUE, 7);
        candidate.add(first);
        candidate.add(second);

        assertEquals(first, candidate.find(3).orElseThrow());
        assertEquals(List.of(first, second), candidate.orders());
        assertEquals(12, candidate.totalQuantity());
        assertFalse(candidate.isEmpty());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidAdditions")
    void rejectsInvalidAdditionsWithoutMutation(
            String scenario, Order invalidOrder, Class<? extends RuntimeException> expectedError) {
        Order first = order(1, 5);
        level.add(first);
        List<Order> before = level.orders();

        assertThrows(expectedError, () -> level.add(invalidOrder));
        assertState(before);
    }

    private static Stream<Arguments> invalidAdditions() {
        return Stream.of(
                arguments("null order", null, NullPointerException.class),
                arguments("duplicate ID", order(1, 9), IllegalArgumentException.class),
                arguments("wrong side", new Order(2, Side.SELL, 100, 7), IllegalArgumentException.class),
                arguments("wrong price", new Order(2, Side.BUY, 101, 7), IllegalArgumentException.class));
    }

    @Test
    void checksOverflowBeforeAddingAndAllowsExactMaximum() {
        level.add(order(1, Long.MAX_VALUE - 1));
        level.add(order(2, 1));
        assertEquals(Long.MAX_VALUE, level.totalQuantity());
        List<Order> before = level.orders();

        assertThrows(ArithmeticException.class, () -> level.add(order(3, 1)));
        assertState(before);
        assertTrue(level.find(3).isEmpty());
        level.reduce(1, 1);
        level.add(order(3, 1));
        assertEquals(Long.MAX_VALUE, level.totalQuantity());
    }

    @ParameterizedTest
    @ValueSource(longs = {1, 2, 3})
    void partialReductionPreservesEveryPosition(long id) {
        level.add(order(1, 5));
        level.add(order(2, 5));
        level.add(order(3, 5));
        level.find(id);
        level.reduce(id, 2);

        assertState(List.of(order(1, id == 1 ? 3 : 5),
                order(2, id == 2 ? 3 : 5), order(3, id == 3 ? 3 : 5)));
    }

    @ParameterizedTest
    @ValueSource(longs = {Long.MIN_VALUE, -1, 0, 6, Long.MAX_VALUE})
    void invalidReductionLeavesStateUnchanged(long quantity) {
        level.add(order(1, 5));
        level.add(order(2, 7));
        List<Order> before = level.orders();
        assertThrows(IllegalArgumentException.class, () -> level.reduce(1, quantity));
        assertState(before);
    }

    @Test
    void unknownMutationsLeaveStateUnchanged() {
        level.add(order(1, 5));
        List<Order> before = level.orders();
        assertThrows(NoSuchElementException.class, () -> level.reduce(2, 1));
        assertState(before);
        assertThrows(NoSuchElementException.class, () -> level.remove(2));
        assertState(before);
    }

    @ParameterizedTest
    @ValueSource(longs = {1, 2, 3})
    void removalPreservesSurvivors(long id) {
        level.add(order(1, 5));
        level.add(order(2, 5));
        level.add(order(3, 5));
        assertEquals(order(id, 5), level.remove(id));
        assertTrue(level.find(id).isEmpty());
        assertState(List.of(order(1, 5), order(2, 5), order(3, 5)).stream()
                .filter(order -> order.orderId() != id).toList());
    }

    @Test
    void fullReductionRemovesOrderAndEmptiesLevel() {
        level.add(order(1, 5));
        level.add(order(2, 7));
        level.reduce(1, 5);
        assertState(List.of(order(2, 7)));
        assertTrue(level.find(1).isEmpty());
        level.reduce(2, 7);
        assertState(List.of());
    }

    @Test
    void fullReductionHandlesMaximumQuantity() {
        level.add(order(1, Long.MAX_VALUE));
        level.reduce(1, Long.MAX_VALUE);
        assertState(List.of());
        assertTrue(level.find(1).isEmpty());
    }

    @Test
    void removedIdCanBeAddedAgainAtTail() {
        level.add(order(1, 5));
        level.add(order(2, 7));
        level.remove(1);
        level.add(order(1, 3));
        assertState(List.of(order(2, 7), order(1, 3)));
        level.remove(2);
        level.remove(1);
        assertState(List.of());
    }

    @Test
    void snapshotsCannotMutateLevelAndDoNotChangeAfterUpdates() {
        Order original = order(1, 5);
        level.add(original);
        List<Order> snapshot = level.orders();
        assertThrows(UnsupportedOperationException.class, snapshot::clear);
        assertState(List.of(original));
        level.reduce(1, 2);
        level.add(order(2, 7));
        assertEquals(List.of(original), snapshot);
        assertEquals(5, original.remainingQuantity());
        assertState(List.of(order(1, 3), order(2, 7)));
    }

    @Test
    void deterministicSequenceMatchesIndependentListModel() {
        Random random = new Random(101);
        List<Order> reference = new ArrayList<>();
        long nextId = 1;
        for (int step = 0; step < 500; step++) {
            int operation = reference.isEmpty() ? 0 : random.nextInt(3);
            if (operation == 0) {
                Order added = order(nextId++, random.nextInt(20) + 1);
                level.add(added);
                reference.add(added);
            } else {
                int index = random.nextInt(reference.size());
                Order selected = reference.get(index);
                if (operation == 1) {
                    long quantity = random.nextLong(selected.remainingQuantity()) + 1;
                    level.reduce(selected.orderId(), quantity);
                    long remaining = selected.remainingQuantity() - quantity;
                    if (remaining == 0) {
                        reference.remove(index);
                    } else {
                        reference.set(index, order(selected.orderId(), remaining));
                    }
                } else {
                    level.remove(selected.orderId());
                    reference.remove(index);
                }
            }
            assertState(reference);
        }
    }

    private static Order order(long id, long quantity) {
        return new Order(id, Side.BUY, 100, quantity);
    }

    private void assertState(List<Order> expected) {
        assertEquals(expected, level.orders());
        long expectedTotal = 0;
        for (Order order : expected) {
            expectedTotal = Math.addExact(expectedTotal, order.remainingQuantity());
            assertEquals(order, level.find(order.orderId()).orElseThrow());
        }
        assertEquals(expectedTotal, level.totalQuantity());
        assertEquals(expected.isEmpty(), level.isEmpty());
    }
}
