package org.hft.marketdata.disruptor;

import com.lmax.disruptor.EventHandler;

/** Single-writer observation strategy for one instrument quoted by several sources. */
final class StrategyHandler implements EventHandler<QuoteEvent> {
    private final ValidationHandler validation;
    private final long[] bids;
    private final long[] asks;
    private long processed;
    private long actionable;
    private long bestBid;
    private long bestAsk;

    StrategyHandler(int sources, ValidationHandler validation) {
        this.validation = validation;
        bids = new long[sources];
        asks = new long[sources];
    }

    @Override
    public void onEvent(QuoteEvent event, long sequence, boolean endOfBatch) {
        processed++;
        if (!validation.accepted(sequence)) return;
        int source = (int) event.producerId;
        // Copy values, never retain the reusable event.
        bids[source] = event.bid;
        asks[source] = event.ask;
        bestBid = 0;
        bestAsk = Long.MAX_VALUE;
        boolean allSourcesReady = true;
        for (int i = 0; i < bids.length; i++) {
            if (bids[i] == 0) allSourcesReady = false;
            bestBid = Math.max(bestBid, bids[i]);
            if (asks[i] != 0) bestAsk = Math.min(bestAsk, asks[i]);
        }
        // An observation, not an execution or a claim of real arbitrage profitability.
        if (allSourcesReady && bestBid > bestAsk) actionable++;
    }

    QuotePipeline.Result result(long journaled, long rejected) {
        return new QuotePipeline.Result(journaled, processed, rejected, actionable,
                bestBid, bestAsk == Long.MAX_VALUE ? 0 : bestAsk);
    }
}
