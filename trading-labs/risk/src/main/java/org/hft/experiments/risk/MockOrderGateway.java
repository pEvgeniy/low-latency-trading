package org.hft.experiments.risk;

import java.util.ArrayList;
import java.util.List;

/**
 * Deterministic transport outcomes; capability validation precedes any recorded attempt.
 */
public final class MockOrderGateway implements OrderGateway {
    public enum Mode {SENT, NOT_SENT, UNKNOWN, THROW_NOT_SENT, THROW_UNKNOWN}

    private Mode mode = Mode.SENT;
    private final List<String> attempts = new ArrayList<>();

    public synchronized void mode(Mode mode) {
        this.mode = java.util.Objects.requireNonNull(mode);
    }

    public synchronized List<String> attempts() {
        return List.copyOf(attempts);
    }

    @Override
    public Outcome submit(RiskReservation reservation) {
        reservation.verifyDispatch(); // Never acquire the risk monitor while holding the mock monitor.
        synchronized (this) {
            attempts.add(reservation.requestId());
            return switch (mode) {
                case SENT -> Outcome.SENT;
                case NOT_SENT -> Outcome.DEFINITELY_NOT_SENT;
                case UNKNOWN -> Outcome.UNKNOWN;
                case THROW_NOT_SENT -> throw new NotSentException("encoder rejected before transport");
                case THROW_UNKNOWN -> throw new IllegalStateException("send outcome unknown");
            };
        }
    }
}
