package org.hft.orders;

import java.math.BigDecimal;
import java.util.Objects;

/** Protocol-neutral cumulative execution reports and cancel rejects.
 * Wire codecs map into this model; the lifecycle tracker and journal do not depend on codecs.
 * Quantities, statuses and execution identity retain the existing lifecycle contract.
 */
public sealed interface OrderReport extends ExecutionJournal.Entry {
    String clOrdId();

    enum ExecType { NEW, TRADE, PENDING_CANCEL, CANCELED, PENDING_REPLACE, REPLACED, REJECTED }
    enum OrdStatus { NEW, PARTIALLY_FILLED, FILLED, CANCELED, PENDING_CANCEL, PENDING_NEW, REJECTED, PENDING_REPLACE }

    record ExecutionReport(String execId, String orderId, String clOrdId, String origClOrdId,
                           String symbol, OwnOrder.Side side, ExecType execType, OrdStatus ordStatus,
                           long orderQty, long cumQty, long leavesQty, BigDecimal price,
                           long lastQty, BigDecimal lastPx) implements OrderReport {
        public ExecutionReport {
            OrderValidation.identifier(execId); OrderValidation.identifier(orderId); OrderValidation.identifier(clOrdId); OrderValidation.identifier(symbol);
            Objects.requireNonNull(origClOrdId); Objects.requireNonNull(side);
            Objects.requireNonNull(execType); Objects.requireNonNull(ordStatus);
            price = OrderValidation.positivePrice(price); lastPx = OrderValidation.decimal(lastPx);
            if (orderQty <= 0 || cumQty < 0 || cumQty > orderQty || leavesQty < 0
                    || leavesQty > orderQty - cumQty || lastQty < 0 || lastPx.signum() < 0) {
                throw new IllegalArgumentException("invalid report quantities");
            }
            if (execType == ExecType.TRADE ? lastQty == 0 || lastPx.signum() == 0
                    : lastQty != 0 || lastPx.signum() != 0) {
                throw new IllegalArgumentException("LastQty/LastPx belong only to Trade");
            }
        }
    }

    /** Cancel rejection has no execution ID: deduplication is by its unique client request ID. */
    record CancelReject(String orderId, String clOrdId, String origClOrdId,
                        OrdStatus ordStatus, OwnOrder.Action responseTo, int reason) implements OrderReport {
        public CancelReject {
            OrderValidation.identifier(orderId); OrderValidation.identifier(clOrdId); OrderValidation.identifier(origClOrdId);
            Objects.requireNonNull(ordStatus); Objects.requireNonNull(responseTo);
            if (responseTo == OwnOrder.Action.NEW || reason < 0) throw new IllegalArgumentException("cancel reject");
        }
    }
}
