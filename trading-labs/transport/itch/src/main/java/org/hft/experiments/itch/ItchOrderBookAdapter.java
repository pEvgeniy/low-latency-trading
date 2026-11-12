package org.hft.experiments.itch;

import org.hft.experiments.orderbook.BookEvent;
import org.hft.experiments.orderbook.BookSnapshot;
import org.hft.experiments.orderbook.L2Projection;
import org.hft.experiments.orderbook.OrderBook;
import org.hft.experiments.orderbook.Side;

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
            case Itch50Decoder.Add add -> book.apply(new BookEvent.Add(reference(add.orderReference()),
                    switch (add.side()) {
                        case 'B' -> Side.BUY;
                        case 'S' -> Side.SELL;
                        default -> throw new IllegalArgumentException("side");
                    }, ticks(add.price()), add.shares()));
            case Itch50Decoder.Execute execute -> book.apply(
                    new BookEvent.Execute(reference(execute.orderReference()), execute.shares()));
            case Itch50Decoder.Cancel cancel -> {
                long id = reference(cancel.orderReference());
                long remaining = book.find(id).orElseThrow().remainingQuantity();
                // ITCH display size reaching zero removes the order; domain partial cancel is strict.
                book.apply(cancel.shares() == remaining ? new BookEvent.Delete(id)
                        : new BookEvent.CancelPartial(id, cancel.shares()));
            }
            case Itch50Decoder.Delete delete -> book.apply(new BookEvent.Delete(reference(delete.orderReference())));
            case Itch50Decoder.Replace replace -> book.apply(new BookEvent.Replace(reference(replace.oldReference()),
                    reference(replace.newReference()), ticks(replace.price()), replace.shares()));
            case Itch50Decoder.Ignored ignored -> {
            }
        }
    }

    public BookSnapshot snapshot() {
        return book.snapshot(Integer.MAX_VALUE);
    }

    public L2Projection projection() {
        return new L2Projection(snapshot());
    }

    /**
     * Same existing OrderBook, rebuilt from immutable snapshots for transaction isolation.
     */
    ItchOrderBookAdapter copy() {
        return fromSnapshot(stockLocate, priceUnitsPerTick, snapshot());
    }

    static ItchOrderBookAdapter fromSnapshot(int stockLocate, long priceUnitsPerTick, BookSnapshot source) {
        var candidate = new ItchOrderBookAdapter(stockLocate, priceUnitsPerTick);
        for (var levels : java.util.List.of(source.bids(), source.asks())) {
            for (var level : levels) {
                for (var order : level.orders()) {
                    candidate.book.apply(new BookEvent.Add(order.orderId(), order.side(),
                            order.priceTicks(), order.remainingQuantity()));
                }
            }
        }
        if (!candidate.snapshot().equals(source)) throw new IllegalArgumentException("inconsistent L3 snapshot");
        return candidate;
    }

    private static long reference(long wireReference) {
        if (wireReference <= 0) throw new IllegalArgumentException("order reference outside domain 1..Long.MAX_VALUE");
        return wireReference;
    }

    private long ticks(long price) {
        if (price <= 0 || price % priceUnitsPerTick != 0) {
            throw new IllegalArgumentException("price must be positive and divisible by Price(4) units per tick");
        }
        return price / priceUnitsPerTick;
    }
}
