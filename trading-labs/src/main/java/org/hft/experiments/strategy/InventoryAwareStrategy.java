package org.hft.experiments.strategy;

import java.util.Objects;
import java.util.Optional;

/**
 * Pure checked integer arithmetic. Half-tick midpoint, outward rounding, conservative gross capacity.
 */
public final class InventoryAwareStrategy implements MarketMakingStrategy {
    @Override
    public QuoteDecision evaluate(MarketSnapshot m, InventorySnapshot i, StrategyParameters p) {
        Objects.requireNonNull(m);
        Objects.requireNonNull(i);
        Objects.requireNonNull(p);
        if (!m.tradingReady()) return empty(QuoteDecision.Reason.NOT_READY);
        if (Math.subtractExact(m.observedNanos(), m.receivedNanos()) > p.maxMarketAgeNanos())
            return empty(QuoteDecision.Reason.STALE);
        long skew = Math.floorDiv(Math.subtractExact(i.position(), p.targetInventory()), p.sharesPerSkewTick());
        long reservation = Math.subtractExact(m.midHalfTicks(), Math.multiplyExact(skew, 2));
        long spread = Math.multiplyExact(p.halfSpreadTicks(), 2);
        long bid = Math.min(Math.floorDiv(Math.subtractExact(reservation, spread), 2), m.bestAskTicks() - 1);
        long ask = Math.max(Math.ceilDiv(Math.addExact(reservation, spread), 2), Math.incrementExact(m.bestBidTicks()));
        // Desired TOTAL for the managed slot, not another new order beside that slot.
        long buyCapacity = Math.subtractExact(Math.subtractExact(p.maxPosition(), i.position()), i.outstandingBuyQty() - i.managedBuyQty());
        long sellCapacity = Math.subtractExact(Math.addExact(p.maxPosition(), i.position()), i.outstandingSellQty() - i.managedSellQty());
        var buy = quote(bid, Math.min(p.quoteSize(), Math.max(0, buyCapacity)));
        var sell = quote(ask, Math.min(p.quoteSize(), Math.max(0, sellCapacity)));
        if (buy.isPresent() && sell.isPresent() && bid >= ask)
            throw new IllegalStateException("crossed desired quotes");
        return new QuoteDecision(buy, sell, QuoteDecision.Reason.QUOTE);
    }

    private static Optional<QuoteDecision.Quote> quote(long price, long qty) {
        return price > 0 && qty > 0 ? Optional.of(new QuoteDecision.Quote(price, qty)) : Optional.empty();
    }

    private static QuoteDecision empty(QuoteDecision.Reason reason) {
        return new QuoteDecision(Optional.empty(), Optional.empty(), reason);
    }
}
