package org.hft.experiments.gateway;

import java.util.Map;
import java.util.Optional;

public record GatewayStatus(State state, boolean tradingReady, boolean transportConnected, boolean reconciled,
                            long reconciliationEpoch, int queued, long availableTokens, Optional<KillReason> killReason,
                            Map<String, CancelAttempt> cancels) {
    public enum State { ACTIVE, HALTED, CANCELLING, RECONCILING }
    public enum CancelState { WAITING, QUEUED, ALREADY_PENDING, SENT, NOT_SENT, UNKNOWN, FAILED, COMPLETE }
    public record CancelAttempt(Optional<String> requestId, CancelState state) { }
    public GatewayStatus { cancels = Map.copyOf(cancels); }
}
