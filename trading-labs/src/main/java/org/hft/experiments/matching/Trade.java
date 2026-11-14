package org.hft.experiments.matching;

/** One matched pair, one quantity and execution price, shared by buyer and seller. */
public record Trade(long tradeId, long restingOrderId, long aggressorOrderId, MatchingOrder.Side aggressorSide,
                    long quantity, long priceTicks) {
    public Trade {
        if (tradeId <= 0 || restingOrderId <= 0 || aggressorOrderId <= 0 || restingOrderId == aggressorOrderId
                || quantity <= 0 || priceTicks <= 0) throw new IllegalArgumentException("trade");
        java.util.Objects.requireNonNull(aggressorSide);
    }
    public long buyOrderId() { return aggressorSide == MatchingOrder.Side.BUY ? aggressorOrderId : restingOrderId; }
    public long sellOrderId() { return aggressorSide == MatchingOrder.Side.SELL ? aggressorOrderId : restingOrderId; }
}
