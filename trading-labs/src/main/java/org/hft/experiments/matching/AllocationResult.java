package org.hft.experiments.matching;

import java.util.List;

/** Immutable plan. Source membership, FIFO order, caps and exact sum are checked by the engine. */
public record AllocationResult(List<Allocation> allocations) {
    public record Allocation(long orderId, long quantity) {
        public Allocation {
            if (orderId <= 0 || quantity < 0) throw new IllegalArgumentException("allocation ID/quantity");
        }
    }
    public AllocationResult { allocations = List.copyOf(allocations); }
}
