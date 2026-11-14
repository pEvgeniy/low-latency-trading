package org.hft.orderbook;

import java.util.*;

/** Aggregated public L2; no synthetic order IDs or L3/FIFO claims. Single-owner baseline.
 * Validate/prepare both sides before publication. Updates SET quantities; zero deletes.
 * O(P + K log P) preparation, bounded by configured levels; no latency claim. */
public final class L2OrderBook {
    public record Level(long priceTicks,long quantity) {
        public Level { if (priceTicks <= 0 || quantity < 0) throw new IllegalArgumentException("L2 level"); }
    }
    public record View(List<Level> bids,List<Level> asks) {
        public View { bids=List.copyOf(bids); asks=List.copyOf(asks); }
    }
    private NavigableMap<Long,Long> bids=new TreeMap<>(), asks=new TreeMap<>();
    private final int maximum;
    public L2OrderBook(int maximum) { if (maximum < 1) throw new IllegalArgumentException("level bound"); this.maximum=maximum; }
    public void snapshot(List<Level> bid,List<Level> ask) { publish(prepare(new TreeMap<>(),bid),prepare(new TreeMap<>(),ask)); }
    public void update(List<Level> bid,List<Level> ask) { publish(prepare(new TreeMap<>(bids),bid),prepare(new TreeMap<>(asks),ask)); }
    private NavigableMap<Long,Long> prepare(NavigableMap<Long,Long> side,List<Level> levels) {
        var seen=new HashSet<Long>();
        for(var level:levels) {
            if(!seen.add(level.priceTicks())) throw new IllegalArgumentException("duplicate price in one update");
            if(level.quantity()==0) side.remove(level.priceTicks()); else side.put(level.priceTicks(),level.quantity());
        }
        if(side.size()>maximum) throw new IllegalStateException("price-level capacity exceeded");
        return side;
    }
    private void publish(NavigableMap<Long,Long> bid,NavigableMap<Long,Long> ask) {
        if(!bid.isEmpty() && !ask.isEmpty()) {
            if(bid.lastKey()>=ask.firstKey()) throw new IllegalArgumentException("crossed/locked public L2");
            Math.addExact(bid.lastKey(),ask.firstKey()); // Strategy midpoint must be representable.
        }
        bids=bid; asks=ask;
    }
    public OptionalLong bestBid() { return bids.isEmpty()?OptionalLong.empty():OptionalLong.of(bids.lastKey()); }
    public OptionalLong bestAsk() { return asks.isEmpty()?OptionalLong.empty():OptionalLong.of(asks.firstKey()); }
    public View view() { return new View(levels(bids.descendingMap()),levels(asks)); }
    private static List<Level> levels(Map<Long,Long> side) { return side.entrySet().stream().map(e->new Level(e.getKey(),e.getValue())).toList(); }
}
