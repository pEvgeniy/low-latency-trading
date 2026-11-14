package org.hft.simulation;

import org.hft.matching.*;

public record SimulationConfiguration(long seed, Policy policy, boolean faults, int steps,
                                      int queueCapacity, long eventLimit, long marketDelay, long ownDelay) {
    public enum Policy { FIFO, PRO_RATA }
    public SimulationConfiguration {
        java.util.Objects.requireNonNull(policy);
        if (steps < 1 || queueCapacity < 1 || eventLimit < 1 || marketDelay < 0 || ownDelay < 0)
            throw new IllegalArgumentException("simulation configuration");
        Math.multiplyExact((long) steps + 100, 1_000_000_000L);
    }
    public static SimulationConfiguration replay(Policy policy, boolean faults) {
        return new SimulationConfiguration(2401, policy, faults, 10_000, 30_000, 500_000, 1, 2);
    }
    AllocationPolicy allocation() { return policy == Policy.FIFO ? new FifoAllocationPolicy() : new ProRataAllocationPolicy(); }
}
