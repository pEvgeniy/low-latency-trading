package org.hft.orders;

import java.math.BigDecimal;
import java.util.Objects;

/** Native application update for protocols without FIX cumulative report fields. Quantity is incremental
 * for FILL/REDUCED, accepted total for ACCEPTED, and remaining quantity for REPLACED.
 * eventId is scoped by the adapter's account/day; it is not an invented FIX ExecID.
 */
public record OrderUpdate(String eventId, Kind kind, String clOrdId, String origClOrdId,
                          String exchangeOrderId, String symbol, OwnOrder.Side side,
                          long quantity, BigDecimal price, boolean dead) implements ExecutionJournal.Entry {
    public enum Kind { ACCEPTED, FILL, REDUCED, REPLACED, REJECTED, CANCEL_PENDING, CANCEL_REJECTED }
    public OrderUpdate {
        OrderValidation.identifier(eventId); OrderValidation.identifier(clOrdId);
        Objects.requireNonNull(kind); Objects.requireNonNull(origClOrdId);
        Objects.requireNonNull(exchangeOrderId); Objects.requireNonNull(symbol); Objects.requireNonNull(side);
        price = OrderValidation.decimal(price);
        if (quantity < 0 || price.signum() < 0) throw new IllegalArgumentException("native quantities/price");
    }
}
