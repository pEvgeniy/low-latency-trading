package org.hft.experiments.strategy;

public record StrategyParameters(long targetInventory, long maxPosition, long quoteSize, long halfSpreadTicks,
                                 long sharesPerSkewTick, long requoteThresholdTicks,
                                 long maxMarketAgeNanos, long commandTtlNanos) {
    public StrategyParameters {
        if (maxPosition <= 0 || targetInventory < -maxPosition || targetInventory > maxPosition || quoteSize <= 0
                || halfSpreadTicks <= 0 || sharesPerSkewTick <= 0 || requoteThresholdTicks <= 0
                || maxMarketAgeNanos < 0 || commandTtlNanos <= 0) throw new IllegalArgumentException("strategy parameters");
    }
    public static StrategyParameters defaults() { return new StrategyParameters(0, 100, 10, 2, 40, 2, 1_000_000_000L, 250_000_000L); }
}
