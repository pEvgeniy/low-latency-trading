package org.hft.experiments.risk;

import org.hft.experiments.fix.OrderCommand;

/**
 * Opaque, identity-checked capability. Constructed only by the risk manager after reserving exposure.
 */
public final class RiskReservation {
    public enum State {RESERVED, SENDING, SENT, NOT_SENT, UNKNOWN, RECONCILED}

    private final PreTradeRiskManager owner;
    private final String account;
    private final OrderCommand command;

    RiskReservation(PreTradeRiskManager owner, String account, OrderCommand command) {
        this.owner = owner;
        this.account = account;
        this.command = command;
    }

    public String account() {
        return account;
    }

    public OrderCommand command() {
        return command;
    }

    public String requestId() {
        return command.requestId();
    }

    /**
     * A gateway must check this before touching transport; direct/unreserved/repeated dispatch is forbidden.
     */
    public void verifyDispatch() {
        owner.verifyDispatch(this);
    }
}
