package org.hft.experiments.strategy;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class QuoteCalculationTest {
    private final InventoryAwareStrategy strategy = new InventoryAwareStrategy();
    private final StrategyParameters parameters = StrategyParameters.defaults();
    private QuoteDecision at(long position) { return strategy.evaluate(market(10000, 10002), new InventorySnapshot(position, 0, 0), parameters); }
    static MarketSnapshot market(long bid, long ask) { return new MarketSnapshot("TEST", bid, ask, 0, 0, true); }

    @Test void requiredZeroPlus40Minus40Quotes() {
        for (var sample : List.of(new long[]{0,9999,10003}, new long[]{40,9998,10002}, new long[]{-40,10000,10004})) {
            var q = at(sample[0]); assertEquals(sample[1], q.bid().orElseThrow().priceTicks());
            assertEquals(sample[2], q.ask().orElseThrow().priceTicks()); assertEquals(10, q.bid().orElseThrow().quantity());
        }
    }
    @Test void oddMidpointPreservesHalfTickAndRoundsOutwards() {
        var q = strategy.evaluate(market(10000, 10003), new InventorySnapshot(0,0,0), parameters);
        assertEquals(20003, market(10000,10003).midHalfTicks());
        assertEquals(9999, q.bid().orElseThrow().priceTicks()); assertEquals(10004, q.ask().orElseThrow().priceTicks());
    }
    @Test void floorDivNegativeSkewAndExtremeSkewStayPassive() {
        assertEquals(10000, at(-1).bid().orElseThrow().priceTicks());
        for (long p : new long[]{-200,-100,-99,-40,0,40,99,100,200}) {
            var q = at(p);
            q.bid().ifPresent(b -> assertTrue(b.priceTicks() < 10002)); q.ask().ifPresent(a -> assertTrue(a.priceTicks() > 10000));
            if (q.bid().isPresent() && q.ask().isPresent()) assertTrue(q.bid().orElseThrow().priceTicks() < q.ask().orElseThrow().priceTicks());
        }
    }
    @Test void outstandingGrossCapacityIsNotNettedAndLimitsBothSides() {
        assertEquals(5, at(95).bid().orElseThrow().quantity()); assertTrue(at(100).bid().isEmpty());
        assertEquals(5, at(-95).ask().orElseThrow().quantity()); assertTrue(at(-100).ask().isEmpty());
        var q = strategy.evaluate(market(10000,10002), new InventorySnapshot(95,5,100), parameters);
        assertTrue(q.bid().isEmpty()); assertEquals(10, q.ask().orElseThrow().quantity());
        assertTrue(strategy.evaluate(market(10000,10002), new InventorySnapshot(-95,100,5), parameters).ask().isEmpty());
    }
    @Test void staleNotReadyAndLowPriceSuppressInvalidQuotes() {
        var stale = new MarketSnapshot("TEST",10000,10002,0,1_000_000_001L,true);
        assertEquals(QuoteDecision.Reason.STALE, strategy.evaluate(stale,new InventorySnapshot(0,0,0),parameters).reason());
        assertTrue(strategy.evaluate(new MarketSnapshot("TEST",10000,10002,0,0,false),new InventorySnapshot(0,0,0),parameters).bid().isEmpty());
        assertTrue(strategy.evaluate(market(1,2),new InventorySnapshot(0,0,0),parameters).bid().isEmpty());
    }
    @Test void managedSlotIsATotalDesiredOrderAndOtherOutstandingStillConsumesCapacity() {
        var q = strategy.evaluate(market(10000,10002),new InventorySnapshot(90,10,10,10,10),parameters);
        assertEquals(10,q.bid().orElseThrow().quantity());
        assertTrue(strategy.evaluate(market(10000,10002),new InventorySnapshot(90,10,10),parameters).bid().isEmpty());
        assertEquals(5,strategy.evaluate(market(10000,10002),new InventorySnapshot(95,5,0,5,0),parameters).bid().orElseThrow().quantity());
    }
    @Test void arithmeticOverflowAndInvalidInputsAreExplicit() {
        assertThrows(ArithmeticException.class, () -> strategy.evaluate(market(Long.MAX_VALUE-1,Long.MAX_VALUE),new InventorySnapshot(0,0,0),parameters));
        assertThrows(ArithmeticException.class, () -> strategy.evaluate(market(10000,10002),new InventorySnapshot(Long.MIN_VALUE,0,0),parameters));
        assertThrows(IllegalArgumentException.class, () -> market(100,100));
        assertThrows(IllegalArgumentException.class, () -> new InventorySnapshot(0,-1,0));
        assertThrows(IllegalArgumentException.class, () -> new StrategyParameters(0,100,0,2,40,2,1,1));
    }
}
