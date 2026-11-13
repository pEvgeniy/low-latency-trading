package org.hft.strategy;

@FunctionalInterface
public interface MarketMakingStrategy {
    QuoteDecision evaluate(MarketSnapshot market, InventorySnapshot inventory, StrategyParameters parameters);
}
