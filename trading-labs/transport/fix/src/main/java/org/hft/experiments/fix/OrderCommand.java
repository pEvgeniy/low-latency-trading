package org.hft.experiments.fix;

import java.math.BigDecimal;
import java.util.Objects;

public sealed interface OrderCommand extends ExecutionJournal.Entry {
    String requestId();

    record New(String requestId, String symbol, OwnOrder.Side side, long quantity, BigDecimal price) implements OrderCommand {
        public New {
            OwnOrder.id(requestId); OwnOrder.id(symbol); Objects.requireNonNull(side);
            if (quantity <= 0) throw new IllegalArgumentException("quantity");
            price = OwnOrder.positivePrice(price);
        }
    }
    record Cancel(String requestId, String rootId) implements OrderCommand {
        public Cancel { OwnOrder.id(requestId); OwnOrder.id(rootId); }
    }
    /** quantity is the TOTAL chain OrderQty, including executions already received. */
    record Replace(String requestId, String rootId, long quantity, BigDecimal price) implements OrderCommand {
        public Replace {
            OwnOrder.id(requestId); OwnOrder.id(rootId);
            if (quantity <= 0) throw new IllegalArgumentException("quantity");
            price = OwnOrder.positivePrice(price);
        }
    }
}
