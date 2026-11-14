package org.hft.experiments.matching;

import java.util.ArrayList;

public final class FifoAllocationPolicy implements AllocationPolicy {
    @Override public AllocationResult allocate(MatchingEngineSnapshot.Level level, long incomingQuantity) {
        long remaining = AllocationSupport.matchQuantity(level, incomingQuantity);
        var result = new ArrayList<AllocationResult.Allocation>();
        for (var order : level.orders()) {
            long quantity = Math.min(remaining, order.remainingQuantity());
            result.add(new AllocationResult.Allocation(order.orderId(), quantity)); remaining -= quantity;
        }
        return new AllocationResult(result);
    }
}
