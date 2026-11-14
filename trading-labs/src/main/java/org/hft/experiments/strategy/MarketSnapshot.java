package org.hft.experiments.strategy;

/** Observed exogenous market, whole price ticks. observedNanos is the evaluation clock sample. */
public record MarketSnapshot(String symbol, long bestBidTicks, long bestAskTicks,
                             long receivedNanos, long observedNanos, boolean tradingReady) {
    public MarketSnapshot {
        if (symbol == null || symbol.isBlank() || bestBidTicks <= 0 || bestAskTicks <= bestBidTicks
                || receivedNanos < 0 || observedNanos < receivedNanos) throw new IllegalArgumentException("market snapshot");
    }
    public long midHalfTicks() { return Math.addExact(bestBidTicks, bestAskTicks); }
}
