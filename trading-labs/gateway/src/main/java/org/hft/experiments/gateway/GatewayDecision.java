package org.hft.experiments.gateway;

import org.hft.experiments.risk.RiskDecision;
import java.util.Optional;

public record GatewayDecision(Disposition disposition, Reason reason, Optional<RiskDecision> riskDecision) {
    public enum Disposition { ALLOWED, QUEUED, SENT, REJECTED, NOT_SENT, UNKNOWN }
    public enum Reason { NONE, HALTED, RECONCILING, NOT_READY, EXPIRED, QUEUE_FULL, DUPLICATE_REQUEST, RISK_REJECTED, LOCAL_NOT_SENT, UNKNOWN_SEND, INTERNAL_ERROR }
    static GatewayDecision of(Disposition disposition, Reason reason) { return new GatewayDecision(disposition, reason, Optional.empty()); }
}
