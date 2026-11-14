package org.hft.experiments.matching;

import java.util.List;
import java.util.Objects;

/** Immutable per-command publication batch, retained until successful downstream publication. */
public record MatchResult(long batchId, String symbol, MatchingCommand command, MatchingOrder order,
                          List<MatchingEvent> events) {
    public MatchResult {
        if (batchId <= 0) throw new IllegalArgumentException("batch ID");
        MatchingOrder.text(symbol); Objects.requireNonNull(command); Objects.requireNonNull(order);
        events = List.copyOf(events);
        if (events.isEmpty()) throw new IllegalArgumentException("empty matching result");
    }
    public List<Trade> trades() {
        return events.stream().filter(e -> e instanceof MatchingEvent.Traded).map(e -> ((MatchingEvent.Traded) e).trade()).toList();
    }
}
