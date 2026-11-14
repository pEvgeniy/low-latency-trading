package org.hft.paper;

import org.hft.orders.OwnOrder;
import java.math.BigDecimal;

/** Detached simulator authority. IDs are independent of all public market order IDs. */
public record PaperOrderState(String clientOrderId,String instrument,OwnOrder.Side side,BigDecimal limitPrice,
        long originalQuantity,long remainingQuantity,long cumulativeQuantity,OwnOrder.Status status,
        String exchangeOrderId,long creationSequence,long ackSequence,long cancelSequence,String policy) { }
