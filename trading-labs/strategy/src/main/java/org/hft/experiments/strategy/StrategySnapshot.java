package org.hft.experiments.strategy;

/** cash/PnL: half-tick*share; midPrice: half-ticks; position/quantities: shares. No fees. */
public record StrategySnapshot(long cash, long position, long midPrice, long markToMarketPnL,
                               long totalBuyQty, long totalSellQty, long fillCount, long quoteUpdates,
                               long riskRejects, long cancelRequests, long negativeMarkouts) { }
