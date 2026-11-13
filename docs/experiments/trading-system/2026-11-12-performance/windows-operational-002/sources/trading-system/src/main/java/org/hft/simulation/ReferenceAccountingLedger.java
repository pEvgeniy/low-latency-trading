package org.hft.simulation;

import org.hft.matching.MatchingOrder;
import java.math.BigInteger;
import java.util.*;

/** Independent re-fold of authoritative trades. BigInteger avoids sharing production accounting arithmetic. */
public final class ReferenceAccountingLedger {
    public record Snapshot(long position, long cash, long buyQuantity, long sellQuantity, long fillCount, long mtm) { }
    private record Key(long trade, long order) { }
    static Snapshot calculate(List<SimulatedExchange.Execution> executions, long midHalfTicks) {
        var seen = new HashMap<Key, SimulatedExchange.Execution>();
        BigInteger position = BigInteger.ZERO, cash = BigInteger.ZERO, buy = BigInteger.ZERO, sell = BigInteger.ZERO;
        for (var e : executions) {
            var old = seen.putIfAbsent(new Key(e.tradeId(), e.orderId()), e);
            if (old != null) { if (!old.equals(e)) throw new IllegalArgumentException("conflicting authoritative trade"); continue; }
            var qty = BigInteger.valueOf(e.quantity()); var value = qty.multiply(BigInteger.valueOf(e.priceTicks())).shiftLeft(1);
            if (e.side() == MatchingOrder.Side.BUY) { position = position.add(qty); cash = cash.subtract(value); buy = buy.add(qty); }
            else { position = position.subtract(qty); cash = cash.add(value); sell = sell.add(qty); }
        }
        return new Snapshot(position.longValueExact(), cash.longValueExact(), buy.longValueExact(), sell.longValueExact(), seen.size(),
                cash.add(position.multiply(BigInteger.valueOf(midHalfTicks))).longValueExact());
    }
}
