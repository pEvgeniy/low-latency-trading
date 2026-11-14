package org.hft.experiments.orderbook;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.Random;
import java.util.Comparator;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.EnumSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OrderBookModelTest {
    @ParameterizedTest
    @EnumSource(Side.class)
    void maximumPriceIsPresentInReferenceAndBook(Side side) {
        OrderBook book = new OrderBook();
        Order order = new Order(1, side, Long.MAX_VALUE, 1);
        book.apply(new BookEvent.Add(1, side, Long.MAX_VALUE, 1));
        assertEquals(OptionalLong.of(Long.MAX_VALUE), referenceBest(List.of(order), side));
        assertEquals(referenceBest(List.of(order), side), side == Side.BUY ? book.bestBid() : book.bestAsk());
        assertEquals(referenceSnapshot(List.of(order)), book.snapshot(Integer.MAX_VALUE));
    }

    @ParameterizedTest
    @ValueSource(longs = {1, 101, 2026})
    void eventReplayMatchesIndependentListModelAfterEveryStep(long seed) {
        OrderBook book = new OrderBook();
        OrderBook replay = new OrderBook();
        List<Order> reference = new ArrayList<>();
        Random random = new Random(seed);
        long nextId = 1;
        for (int step = 0; step < 1000; step++) {
            int operation = reference.isEmpty() ? 0 : random.nextInt(5);
            BookEvent event;
            if (operation == 0) {
                Order order = new Order(nextId++, random.nextBoolean() ? Side.BUY : Side.SELL,
                        randomPrice(random), 1 + random.nextInt(20));
                reference.add(order);
                event = new BookEvent.Add(order.orderId(), order.side(), order.priceTicks(), order.remainingQuantity());
            } else {
                int index = random.nextInt(reference.size());
                Order old = reference.get(index);
                if (operation == 1 || operation == 2) {
                    // Quantity one cannot be partially cancelled; execute it instead.
                    boolean cancel = operation == 2 && old.remainingQuantity() > 1;
                    long bound = old.remainingQuantity() - (cancel ? 1 : 0);
                    long quantity = 1 + random.nextLong(bound);
                    event = cancel ? new BookEvent.CancelPartial(old.orderId(), quantity)
                            : new BookEvent.Execute(old.orderId(), quantity);
                    long remaining = old.remainingQuantity() - quantity;
                    if (remaining == 0) {
                        reference.remove(index);
                    } else {
                        reference.set(index, new Order(old.orderId(), old.side(), old.priceTicks(), remaining));
                    }
                } else if (operation == 3) {
                    event = new BookEvent.Delete(old.orderId());
                    reference.remove(index);
                } else {
                    Order replacement = new Order(nextId++, old.side(),
                            randomPrice(random), 1 + random.nextInt(20));
                    event = new BookEvent.Replace(old.orderId(), replacement.orderId(),
                            replacement.priceTicks(), replacement.remainingQuantity());
                    reference.remove(index);
                    reference.add(replacement);
                }
            }
            book.apply(event);
            replay.apply(event);
            BookSnapshot expectedSnapshot = referenceSnapshot(reference);
            assertEquals(expectedSnapshot, book.snapshot(Integer.MAX_VALUE), "seed=" + seed + ", step=" + step);
            assertEquals(expectedSnapshot, replay.snapshot(Integer.MAX_VALUE));
            assertEquals(book.checksum(), replay.checksum());
            for (Side side : Side.values()) {
                for (long price = 100; price <= 104; price++) {
                    List<Order> expected = new ArrayList<>();
                    long total = 0;
                    for (Order order : reference) {
                        if (order.side() == side && order.priceTicks() == price) {
                            expected.add(order);
                            total += order.remainingQuantity();
                        }
                    }
                    assertEquals(expected, book.orders(side, price), "seed=" + seed + ", step=" + step);
                    assertEquals(total, book.levelQuantity(side, price));
                    assertEquals(expected, replay.orders(side, price));
                }
            }
            for (long id = 1; id < nextId; id++) {
                Order expected = null;
                for (Order order : reference) {
                    if (order.orderId() == id) {
                        expected = order;
                        break;
                    }
                }
                assertEquals(java.util.Optional.ofNullable(expected), book.find(id));
            }
            OptionalLong expectedBid = referenceBest(reference, Side.BUY);
            OptionalLong expectedAsk = referenceBest(reference, Side.SELL);
            assertEquals(expectedBid, book.bestBid());
            assertEquals(expectedAsk, book.bestAsk());
            assertEquals(book.bestBid(), replay.bestBid());
            assertEquals(book.bestAsk(), replay.bestAsk());
        }
    }

    private static long randomPrice(Random random) {
        return switch (random.nextInt(7)) {
            case 0 -> 1;
            case 1 -> Long.MAX_VALUE;
            default -> 100 + random.nextInt(5);
        };
    }

    private static OptionalLong referenceBest(List<Order> orders, Side side) {
        var prices = orders.stream().filter(order -> order.side() == side).mapToLong(Order::priceTicks);
        return side == Side.BUY ? prices.max() : prices.min();
    }

    private static BookSnapshot referenceSnapshot(List<Order> orders) {
        return new BookSnapshot(referenceLevels(orders, Side.BUY), referenceLevels(orders, Side.SELL));
    }

    private static List<BookSnapshot.Level> referenceLevels(List<Order> orders, Side side) {
        Comparator<Long> priceOrder = side == Side.BUY ? Comparator.reverseOrder() : Comparator.naturalOrder();
        return orders.stream().filter(order -> order.side() == side).map(Order::priceTicks).distinct()
                .sorted(priceOrder).map(price -> {
                    List<Order> fifo = orders.stream()
                            .filter(order -> order.side() == side && order.priceTicks() == price).toList();
                    long total = 0;
                    for (Order order : fifo) {
                        total = Math.addExact(total, order.remainingQuantity());
                    }
                    return new BookSnapshot.Level(price, total, fifo);
                }).toList();
    }
}
