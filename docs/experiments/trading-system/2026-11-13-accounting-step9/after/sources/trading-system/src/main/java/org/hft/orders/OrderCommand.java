package org.hft.orders;

import java.math.BigDecimal;
import java.util.Objects;

public sealed interface OrderCommand extends ExecutionJournal.Entry {
    String requestId();

    record New(String requestId, String symbol, OwnOrder.Side side, long quantity, BigDecimal price) implements OrderCommand {
        public New {
            OrderValidation.identifier(requestId); OrderValidation.identifier(symbol); Objects.requireNonNull(side);
            if (quantity <= 0) throw new IllegalArgumentException("quantity");
            price = OrderValidation.positivePrice(price);
        }
    }
    record Cancel(String requestId, String rootId) implements OrderCommand {
        public Cancel { OrderValidation.identifier(requestId); OrderValidation.identifier(rootId); }
    }
    /** quantity is the TOTAL chain OrderQty, including executions already received. */
    record Replace(String requestId, String rootId, long quantity, BigDecimal price) implements OrderCommand {
        public Replace {
            OrderValidation.identifier(requestId); OrderValidation.identifier(rootId);
            if (quantity <= 0) throw new IllegalArgumentException("quantity");
            price = OrderValidation.positivePrice(price);
        }
    }
}
