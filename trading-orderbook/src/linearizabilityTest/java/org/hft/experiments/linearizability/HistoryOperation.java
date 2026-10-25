package org.hft.experiments.linearizability;

import java.util.Objects;

/** Completed normal calls only. PUSH has a null (void) result; POP null means empty. */
public record HistoryOperation(long id, int threadId, OperationType type, Long argument,
                               Long result, long invocationOrder, long responseOrder) {
    public HistoryOperation {
        Objects.requireNonNull(type, "type");
        if (id <= 0 || threadId < 0 || invocationOrder <= 0 || responseOrder <= invocationOrder) {
            throw new IllegalArgumentException("Invalid identity, thread or interval");
        }
        if (type == OperationType.PUSH && (argument == null || result != null)) {
            throw new IllegalArgumentException("PUSH requires an argument and a void (null) result");
        }
        if (type == OperationType.POP && argument != null) {
            throw new IllegalArgumentException("POP has no argument");
        }
    }
}
