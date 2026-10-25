package org.hft.experiments.linearizability;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Exhaustive bounded search from an empty stack; malformed histories throw. No shared state. */
public final class LinearizabilityChecker {
    public static final int MAX_OPERATIONS = 10;

    public boolean isLinearizable(List<HistoryOperation> history) {
        List<HistoryOperation> operations = List.copyOf(history);
        int size = operations.size();
        if (size > MAX_OPERATIONS) throw new IllegalArgumentException("At most 10 operations");
        Set<Long> ids = new HashSet<>();
        Set<Long> boundaries = new HashSet<>();
        boolean[][] predecessors = new boolean[size][size];
        for (HistoryOperation operation : operations) {
            if (!ids.add(operation.id()) || !boundaries.add(operation.invocationOrder())
                    || !boundaries.add(operation.responseOrder())) {
                throw new IllegalArgumentException("IDs and recorder boundaries must be unique");
            }
        }
        for (int i = 0; i < size; i++) {
            for (int j = 0; j < size; j++) {
                if (i == j) continue;
                var before = operations.get(j);
                var after = operations.get(i);
                predecessors[i][j] = before.responseOrder() < after.invocationOrder();
                if (before.threadId() == after.threadId()
                        && before.invocationOrder() < after.invocationOrder()
                        && !predecessors[i][j]) {
                    throw new IllegalArgumentException("Calls on one thread must not overlap");
                }
            }
        }
        return search(operations, predecessors, new boolean[size], 0, new SequentialStackModel());
    }

    private boolean search(List<HistoryOperation> history, boolean[][] predecessors,
                           boolean[] used, int depth, SequentialStackModel model) {
        if (depth == history.size()) return true;
        for (int candidate = 0; candidate < history.size(); candidate++) {
            if (used[candidate] || !enabled(candidate, predecessors, used)) continue;
            SequentialStackModel branch = model.copy();
            if (!branch.apply(history.get(candidate))) continue;
            used[candidate] = true;
            boolean found = search(history, predecessors, used, depth + 1, branch);
            used[candidate] = false; // Restore the prefix before trying another candidate.
            if (found) return true;
        }
        return false;
    }

    private boolean enabled(int candidate, boolean[][] predecessors, boolean[] used) {
        for (int other = 0; other < used.length; other++) {
            if (predecessors[candidate][other] && !used[other]) return false;
        }
        return true;
    }
}
