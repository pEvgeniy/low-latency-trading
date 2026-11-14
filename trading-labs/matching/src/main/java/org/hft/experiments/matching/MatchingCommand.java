package org.hft.experiments.matching;

import java.util.Objects;

public sealed interface MatchingCommand {
    String requestId(); long orderId(); String participant();
    record NewOrder(String requestId, long orderId, String participant, MatchingOrder.Side side,
                    long priceTicks, long totalQuantity) implements MatchingCommand {
        public NewOrder {
            validate(requestId, orderId, participant); Objects.requireNonNull(side);
            if (priceTicks <= 0 || totalQuantity <= 0) throw new IllegalArgumentException("price/quantity");
        }
    }
    record CancelOrder(String requestId, long orderId, String participant) implements MatchingCommand {
        public CancelOrder { validate(requestId, orderId, participant); }
    }
    /** totalQuantity includes this chain's already executed CumQty; must remain strictly above CumQty. */
    record ReplaceOrder(String requestId, long orderId, String participant, long priceTicks,
                        long totalQuantity) implements MatchingCommand {
        public ReplaceOrder {
            validate(requestId, orderId, participant);
            if (priceTicks <= 0 || totalQuantity <= 0) throw new IllegalArgumentException("price/quantity");
        }
    }
    private static void validate(String request, long id, String participant) {
        MatchingOrder.text(request); MatchingOrder.text(participant);
        if (id <= 0) throw new IllegalArgumentException("orderId");
    }
}
