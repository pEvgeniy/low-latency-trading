package org.hft.experiments.strategy;

@FunctionalInterface
public interface MarketMakingStrategy {
    QuoteDecision evaluate(MarketSnapshot market, InventorySnapshot inventory, StrategyParameters parameters);
}
