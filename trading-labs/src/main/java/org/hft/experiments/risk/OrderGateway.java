package org.hft.experiments.risk;

/** Synchronous lab boundary. No callback into mutating risk methods and no asynchronous IO in this lab. */
@FunctionalInterface
public interface OrderGateway {
    enum Outcome { SENT, DEFINITELY_NOT_SENT, UNKNOWN }
    Outcome submit(RiskReservation reservation);
    /** Only use with positive proof that no bytes reached transport. Generic exceptions are UNKNOWN. */
    final class NotSentException extends RuntimeException {
        public NotSentException(String message) { super(message); }
    }
}
