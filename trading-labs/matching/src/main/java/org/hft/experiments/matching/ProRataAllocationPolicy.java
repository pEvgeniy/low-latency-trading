package org.hft.experiments.matching;

import java.util.ArrayList;

/** Floor(q_i * match / originalLevelTotal), then one unit per FIFO order until residual is zero.
 * Products that exceed signed long are rejected. Full-level matching needs no multiplication.
 */
public final class ProRataAllocationPolicy implements AllocationPolicy {
    @Override public AllocationResult allocate(MatchingEngineSnapshot.Level level, long incomingQuantity) {
        long match = AllocationSupport.matchQuantity(level, incomingQuantity);
        var quantities = new long[level.orders().size()];
        long residual = match;
        for (int i = 0; i < quantities.length; i++) {
            long source = level.orders().get(i).remainingQuantity();
            quantities[i] = match == level.totalQuantity() ? source
                    : Math.multiplyExact(source, match) / level.totalQuantity();
            residual -= quantities[i];
        }
        // For floors of exact proportions, residual < order count. Never recalculate proportions.
        for (int i = 0; i < quantities.length && residual > 0; i++) {
            if (quantities[i] < level.orders().get(i).remainingQuantity()) { quantities[i]++; residual--; }
        }
        if (residual != 0) throw new IllegalStateException("unallocated pro-rata residual");
        var result = new ArrayList<AllocationResult.Allocation>();
        for (int i = 0; i < quantities.length; i++)
            result.add(new AllocationResult.Allocation(level.orders().get(i).orderId(), quantities[i]));
        return new AllocationResult(result);
    }
}
