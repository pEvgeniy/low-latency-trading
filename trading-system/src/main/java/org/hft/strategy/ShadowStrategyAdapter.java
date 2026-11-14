package org.hft.strategy;

import org.hft.marketdata.InstrumentMetadata;

/** Observational only: no gateway, risk reservation, tracker or execution dependency. */
public final class ShadowStrategyAdapter {
    private final MarketMakingStrategy strategy=new InventoryAwareStrategy();
    private final StrategyParameters parameters=StrategyParameters.defaults();
    private final InventorySnapshot hypothetical;
    public ShadowStrategyAdapter(long inventory) { hypothetical=new InventorySnapshot(inventory,0,0,0,0); }
    public QuoteDecision evaluate(InstrumentMetadata metadata,long bid,long ask,long received,long now) {
        return strategy.evaluate(new MarketSnapshot(metadata.symbol(),bid,ask,received,now,true),hypothetical,parameters);
    }
    public long hypotheticalInventory(){return hypothetical.position();}
    public long maxMarketAgeNanos(){return parameters.maxMarketAgeNanos();}
}
