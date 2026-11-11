package org.hft.experiments.matching;

import java.util.HashSet;
import java.util.Objects;

/** Input validation shared by built-in pure policies, not book mutation. */
final class AllocationSupport {
    private AllocationSupport() { }

    static long matchQuantity(MatchingEngineSnapshot.Level level, long incomingQuantity) {
        Objects.requireNonNull(level);
        if (incomingQuantity <= 0 || level.priceTicks() <= 0 || level.orders().isEmpty())
            throw new IllegalArgumentException("positive incoming quantity/nonempty price level required");
        long sum = 0, priority = 0;
        var ids = new HashSet<Long>();
        var side = level.orders().getFirst().side();
        for (var order : level.orders()) {
            if (order.priceTicks() != level.priceTicks() || order.side() != side || order.remainingQuantity() <= 0
                    || order.remainingQuantity() != order.totalQuantity() - order.cumQuantity()
                    || order.priority() <= priority || !ids.add(order.orderId()))
                throw new IllegalArgumentException("invalid active FIFO level snapshot");
            sum = Math.addExact(sum, order.remainingQuantity()); priority = order.priority();
        }
        if (sum != level.totalQuantity()) throw new IllegalArgumentException("level total mismatch");
        return Math.min(incomingQuantity, sum);
    }
}
