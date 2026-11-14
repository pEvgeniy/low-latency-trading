package org.hft.marketdata;

import org.hft.orderbook.L2OrderBook;

import java.util.Map;

/**
 * Venue boundary. Every call, callback and mutable book belongs to the supplied runtime owner.
 */
public interface MarketDataAdapter extends AutoCloseable {
    record View(InstrumentMetadata metadata, long sequence, long receivedNanos, boolean ready, String state,
                L2OrderBook.View levels, String authorityChecksum) {
    }

    void start();

    void tick();

    Map<String, View> views();

    String diagnostics();

    default boolean failed() {
        return false;
    }

    void close();
}
