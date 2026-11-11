package org.hft.experiments.fix;

import java.math.BigDecimal;
import java.util.Objects;

/** Normalized logical FIX subset. No transport header, MsgSeqNum, checksums or session semantics. */
public sealed interface FixMessage extends ExecutionJournal.Entry {
    String clOrdId();

    enum ExecType { NEW, TRADE, PENDING_CANCEL, CANCELED, PENDING_REPLACE, REPLACED, REJECTED }
    enum OrdStatus { NEW, PARTIALLY_FILLED, FILLED, CANCELED, PENDING_CANCEL, PENDING_NEW, REJECTED, PENDING_REPLACE }

    record ExecutionReport(String execId, String orderId, String clOrdId, String origClOrdId,
                           String symbol, OwnOrder.Side side, ExecType execType, OrdStatus ordStatus,
                           long orderQty, long cumQty, long leavesQty, BigDecimal price,
                           long lastQty, BigDecimal lastPx) implements FixMessage {
        public ExecutionReport {
            OwnOrder.id(execId); OwnOrder.id(orderId); OwnOrder.id(clOrdId); OwnOrder.id(symbol);
            Objects.requireNonNull(origClOrdId); Objects.requireNonNull(side);
            Objects.requireNonNull(execType); Objects.requireNonNull(ordStatus);
            price = OwnOrder.positivePrice(price); lastPx = OwnOrder.decimal(lastPx);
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

    /** FIX Cancel Reject has no ExecID: deduplication is by the unique request ClOrdID. */
    record CancelReject(String orderId, String clOrdId, String origClOrdId,
                        OrdStatus ordStatus, OwnOrder.Action responseTo, int reason) implements FixMessage {
        public CancelReject {
            OwnOrder.id(orderId); OwnOrder.id(clOrdId); OwnOrder.id(origClOrdId);
            Objects.requireNonNull(ordStatus); Objects.requireNonNull(responseTo);
            if (responseTo == OwnOrder.Action.NEW || reason < 0) throw new IllegalArgumentException("cancel reject");
        }
    }
}
