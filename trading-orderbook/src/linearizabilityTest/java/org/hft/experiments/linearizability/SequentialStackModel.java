package org.hft.experiments.linearizability;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;

/** Mutable, thread-confined reference model. Failed comparisons leave it unchanged. */
public final class SequentialStackModel {
    private final Deque<Long> stack;

    public SequentialStackModel() {
        stack = new ArrayDeque<>();
    }

    private SequentialStackModel(Deque<Long> source) {
        stack = new ArrayDeque<>(source);
    }

    public SequentialStackModel copy() {
        return new SequentialStackModel(stack);
    }

    public boolean apply(HistoryOperation operation) {
        Objects.requireNonNull(operation, "operation");
        if (operation.type() == OperationType.PUSH) {
            stack.push(operation.argument());
            return true; // Normal void completion is encoded by the validated PUSH record.
        }
        if (!Objects.equals(stack.peek(), operation.result())) return false;
        stack.poll();
        return true;
    }
}
