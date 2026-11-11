package org.hft.experiments.risk;

import java.util.Map;

/**
 * Immutable detached accounting; BUY/SELL never net their unfilled quantities.
 */
public record RiskSnapshot(boolean tradingReady, boolean killSwitch, boolean reconciliationRequired,
                           Map<PositionKey, Exposure> positions, Scope global,
                           Map<String, Scope> accounts, Map<String, Scope> instruments,
                           Map<String, OrderExposure> orders, Map<String, RiskReservation.State> reservations) {
    public record PositionKey(String account, String symbol) {
    }

    public record Exposure(long position, long outstandingBuyQty, long outstandingSellQty,
                           long outstandingNotional, long worstLong, long worstShort) {
    }

    /**
     * Sum of cell worst magnitudes: no share netting across symbols or accounts.
     */
    public record Scope(long grossWorstPosition, long outstandingNotional) {
    }

    public record OrderExposure(long reservedQty, long reservedNotional) {
    }

    public RiskSnapshot {
        positions = Map.copyOf(positions);
        accounts = Map.copyOf(accounts);
        instruments = Map.copyOf(instruments);
        orders = Map.copyOf(orders);
        reservations = Map.copyOf(reservations);
    }
}
