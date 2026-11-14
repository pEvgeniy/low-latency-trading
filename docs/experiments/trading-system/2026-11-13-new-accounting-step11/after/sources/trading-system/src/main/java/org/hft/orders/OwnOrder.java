package org.hft.orders;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.Optional;

import static org.hft.orders.OrderValidation.*;

/** Immutable own-order chain snapshot. Independent of public market-data orders and book priority. */
public record OwnOrder(String rootId, String acceptedClOrdId, String exchangeOrderId, String symbol, Side side,
                       Status status, long orderQty, long cumQty, long leavesQty, BigDecimal price,
                       long lastQty, BigDecimal lastPx, Optional<Pending> pending, boolean reconciliationRequired) {
    public enum Side { BUY, SELL }
    public enum Status { PENDING_NEW, NEW, PARTIALLY_FILLED, FILLED, CANCELED, REJECTED }
    public enum Action { NEW, CANCEL, REPLACE }

    public record Pending(Action action, String requestId, String origClOrdId, long quantity,
                          BigDecimal price, boolean acknowledged) {
        public Pending {
            Objects.requireNonNull(action);
            identifier(requestId);
            Objects.requireNonNull(origClOrdId);
            if (quantity <= 0) throw new IllegalArgumentException("pending quantity");
            price = positivePrice(price);
        }
    }

    public OwnOrder {
        identifier(rootId); identifier(acceptedClOrdId); identifier(symbol);
        Objects.requireNonNull(exchangeOrderId);
        Objects.requireNonNull(side); Objects.requireNonNull(status); Objects.requireNonNull(pending);
        price = positivePrice(price);
        lastPx = decimal(lastPx);
        if (orderQty <= 0 || cumQty < 0 || cumQty > orderQty || leavesQty < 0
                || leavesQty > orderQty - cumQty || lastQty < 0 || lastQty > cumQty
                || (lastQty == 0 ? lastPx.signum() != 0 : lastPx.signum() <= 0)) {
            throw new IllegalArgumentException("quantity/last execution accounting");
        }
        boolean terminal = status == Status.CANCELED || status == Status.REJECTED || status == Status.FILLED;
        if (terminal ? leavesQty != 0 : leavesQty != orderQty - cumQty) {
            throw new IllegalArgumentException("leaves accounting");
        }
        if ((status == Status.FILLED && cumQty != orderQty)
                || ((status == Status.NEW || status == Status.PENDING_NEW || status == Status.REJECTED) && cumQty != 0)
                || (status == Status.PARTIALLY_FILLED && (cumQty == 0 || cumQty == orderQty))) {
            throw new IllegalArgumentException("status/quantity mismatch");
        }
    }

    public long canceledRemainder() { return status == Status.CANCELED ? orderQty - cumQty : 0; }
    public boolean terminal() { return status == Status.CANCELED || status == Status.REJECTED || status == Status.FILLED; }

}
