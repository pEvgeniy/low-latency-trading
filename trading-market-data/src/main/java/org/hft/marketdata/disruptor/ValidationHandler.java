package org.hft.marketdata.disruptor;

import com.lmax.disruptor.EventHandler;

/** One writer. Strategy reads slot decisions through the Disruptor dependency barrier. */
final class ValidationHandler implements EventHandler<QuoteEvent> {
    private final long[] nextSequence;
    private final boolean[] accepted;
    private final int mask;
    private long rejected;

    ValidationHandler(int producers, int capacity) {
        nextSequence = new long[producers];
        accepted = new boolean[capacity];
        mask = capacity - 1;
    }

    @Override
    public void onEvent(QuoteEvent event, long sequence, boolean endOfBatch) {
        if (event.producerId < 0 || event.producerId >= nextSequence.length) {
            throw new IllegalStateException("Unknown quote source: " + event.producerId);
        }
        int source = (int) event.producerId;
        if (event.localSequence != nextSequence[source]) {
            // A feed gap makes the stream unreliable; do not continue trading on it.
            throw new IllegalStateException("Quote sequence gap/duplicate for source " + source);
        }
        nextSequence[source]++;
        // LLT-010.1 normalized one-tick quote contract. Invalid quotes are journaled but ignored.
        boolean valid = event.bid > 0 && event.bid < Long.MAX_VALUE && event.ask == event.bid + 1;
        accepted[(int) sequence & mask] = valid;
        if (!valid) rejected++;
    }

    boolean accepted(long sequence) { return accepted[(int) sequence & mask]; }
    long rejected() { return rejected; }
}
