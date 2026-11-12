package org.hft.experiments.strategy;

/** Outstanding quantities include pending New/Cancel and uncertain obligations, without BUY/SELL netting. */
public record InventorySnapshot(long position, long outstandingBuyQty, long outstandingSellQty,
                                long managedBuyQty, long managedSellQty) {
    public InventorySnapshot(long position, long outstandingBuyQty, long outstandingSellQty) {
        this(position, outstandingBuyQty, outstandingSellQty, 0, 0);
    }
    public InventorySnapshot {
        if (outstandingBuyQty < 0 || outstandingSellQty < 0 || managedBuyQty < 0 || managedSellQty < 0
                || managedBuyQty > outstandingBuyQty || managedSellQty > outstandingSellQty) throw new IllegalArgumentException("outstanding quantity");
    }
}
