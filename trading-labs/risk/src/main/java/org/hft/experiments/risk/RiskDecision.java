package org.hft.experiments.risk;

import java.util.Optional;

public record RiskDecision(Reason reason, String scope, Optional<RiskReservation> reservation) {
    public enum Reason {
        APPROVED, MAX_ORDER_QTY, MAX_ORDER_NOTIONAL, MAX_POSITION, MAX_OUTSTANDING_NOTIONAL,
        NOT_TRADING_READY, STALE_MARKET_DATA, KILL_SWITCH, UNKNOWN_ACCOUNT, UNKNOWN_INSTRUMENT, PRICE_OUTSIDE_COLLAR,
        DUPLICATE_REQUEST, INVALID_ORDER_STATE, RECONCILIATION_REQUIRED, ARITHMETIC_OVERFLOW, INVALID_PRICE
    }

    public boolean approved() {
        return reason == Reason.APPROVED;
    }

    static RiskDecision rejected(Reason reason, String scope) {
        return new RiskDecision(reason, scope, Optional.empty());
    }

    static RiskDecision approved(RiskReservation reservation) {
        return new RiskDecision(Reason.APPROVED, "", Optional.of(reservation));
    }
}
