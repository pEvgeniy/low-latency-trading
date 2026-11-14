package org.hft.experiments.matching;

/** Pure, deterministic per-level planning, before any fill is applied.
 * Implementations must be stateless: one result entry per source order, in FIFO order,
 * including zero allocations; sum = min(incomingQuantity, level.totalQuantity()).
 * Engine configuration is fixed for its epoch. No callbacks into the engine or external effects.
 */
@FunctionalInterface
public interface AllocationPolicy {
    AllocationResult allocate(MatchingEngineSnapshot.Level level, long incomingQuantity);
}
