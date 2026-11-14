package org.hft.marketdata.itch;

import org.hft.orderbook.BookEvent;
import org.hft.orderbook.BookSnapshot;
import org.hft.orderbook.OrderBook;
import org.hft.orderbook.Side;

import java.util.List;

/**
 * Single-writer projection of one session's configured Stock Locate into the existing L3 book.
 * No directory discovery/matching. ITCH Price(4) units per domain tick are explicit.
 * Domain references must fit positive signed long; decoder itself retains all uint64 bits.
 */
public final class ItchOrderBookAdapter {
    private final int stockLocate;
    private final long priceUnitsPerTick;
    private final OrderBook book = new OrderBook();

    public ItchOrderBookAdapter(int stockLocate, long priceUnitsPerTick) {
        if (stockLocate <= 0 || stockLocate > 0xffff) throw new IllegalArgumentException("stockLocate");
        if (priceUnitsPerTick <= 0) throw new IllegalArgumentException("priceUnitsPerTick");
        this.stockLocate = stockLocate;
        this.priceUnitsPerTick = priceUnitsPerTick;
    }

    /**
     * Non-target and known non-book messages are still counted by the transport owner.
     */
    public void apply(Itch50Decoder.Message message) {
        if (message.header().stockLocate() != stockLocate) return;
        switch (message) {
            case Itch50Decoder.Add add -> applyAdd(add);
            case Itch50Decoder.Execute execute -> applyExecution(execute);
            case Itch50Decoder.Cancel cancel -> applyCancellation(cancel);
            case Itch50Decoder.Delete delete -> applyDeletion(delete);
            case Itch50Decoder.Replace replace -> applyReplacement(replace);
            case Itch50Decoder.Ignored ignored -> {
            }
        }
    }

    private void applyAdd(Itch50Decoder.Add message) {
        book.apply(new BookEvent.Add(requirePositiveOrderReference(message.orderReference()),
                toBookSide(message.side()), toPriceTicks(message.price()), message.shares()));
    }

    private void applyExecution(Itch50Decoder.Execute message) {
        book.apply(new BookEvent.Execute(requirePositiveOrderReference(message.orderReference()), message.shares()));
    }

    private void applyCancellation(Itch50Decoder.Cancel message) {
        long orderId = requirePositiveOrderReference(message.orderReference());
        long remainingQuantity = book.find(orderId).orElseThrow().remainingQuantity();
        // ITCH display size reaching zero removes the order; domain partial cancel is strict.
        book.apply(message.shares() == remainingQuantity ? new BookEvent.Delete(orderId)
                : new BookEvent.CancelPartial(orderId, message.shares()));
    }

    private void applyDeletion(Itch50Decoder.Delete message) {
        book.apply(new BookEvent.Delete(requirePositiveOrderReference(message.orderReference())));
    }

    private void applyReplacement(Itch50Decoder.Replace message) {
        book.apply(new BookEvent.Replace(requirePositiveOrderReference(message.oldReference()),
                requirePositiveOrderReference(message.newReference()), toPriceTicks(message.price()), message.shares()));
    }

    public BookSnapshot snapshot() {
        return book.snapshot(Integer.MAX_VALUE);
    }

    /**
     * Same existing OrderBook, rebuilt from immutable snapshots for transaction isolation.
     */
    ItchOrderBookAdapter copy() {
        return fromSnapshot(stockLocate, priceUnitsPerTick, snapshot());
    }

    static ItchOrderBookAdapter fromSnapshot(int stockLocate, long priceUnitsPerTick, BookSnapshot source) {
        var candidate = new ItchOrderBookAdapter(stockLocate, priceUnitsPerTick);
        candidate.restoreOrdersFromSnapshot(source);
        if (!candidate.snapshot().equals(source)) throw new IllegalArgumentException("inconsistent L3 snapshot");
        return candidate;
    }

    private void restoreOrdersFromSnapshot(BookSnapshot source) {
        for (var levels : List.of(source.bids(), source.asks())) {
            for (var level : levels) {
                for (var order : level.orders()) {
                    book.apply(new BookEvent.Add(order.orderId(), order.side(),
                            order.priceTicks(), order.remainingQuantity()));
                }
            }
        }
    }

    private static Side toBookSide(char wireSide) {
        return switch (wireSide) {
            case 'B' -> Side.BUY;
            case 'S' -> Side.SELL;
            default -> throw new IllegalArgumentException("side");
        };
    }

    private static long requirePositiveOrderReference(long wireReference) {
        if (wireReference <= 0) throw new IllegalArgumentException("order reference outside domain 1..Long.MAX_VALUE");
        return wireReference;
    }

    private long toPriceTicks(long price) {
        if (price <= 0 || price % priceUnitsPerTick != 0) {
            throw new IllegalArgumentException("price must be positive and divisible by Price(4) units per tick");
        }
        return price / priceUnitsPerTick;
    }
}
