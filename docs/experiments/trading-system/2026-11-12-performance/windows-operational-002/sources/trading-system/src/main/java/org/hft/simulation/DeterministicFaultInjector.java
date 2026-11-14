package org.hft.simulation;

import java.util.*;

/** Exact stream ordinal rules. Seed selects replay workload/rules; no ambient randomness or sleeps. */
public final class DeterministicFaultInjector {
    public enum Stream { MARKET_DATA, OWN_EXECUTION, COMMAND }
    public enum Action { DELIVER, DELAY, DUPLICATE, DROP, DISCONNECT, SEND_OUTCOME_UNKNOWN }
    public record Rule(Stream stream, long ordinal, Action action, long delay) {
        public Rule {
            Objects.requireNonNull(stream); Objects.requireNonNull(action);
            if (ordinal < 1 || delay < 0) throw new IllegalArgumentException("fault rule");
            if (action == Action.SEND_OUTCOME_UNKNOWN && stream != Stream.COMMAND) throw new IllegalArgumentException("unknown applies to send");
        }
    }
    private record Key(Stream stream, long ordinal) { }
    private final Map<Key, Rule> rules = new HashMap<>();
    private final EnumMap<Stream, Long> ordinals = new EnumMap<>(Stream.class);
    public DeterministicFaultInjector(List<Rule> rules) {
        for (var rule : List.copyOf(rules)) if (this.rules.put(new Key(rule.stream(), rule.ordinal()), rule) != null)
            throw new IllegalArgumentException("conflicting fault rule");
    }
    public Rule next(Stream stream) {
        long ordinal = Math.incrementExact(ordinals.getOrDefault(stream, 0L)); ordinals.put(stream, ordinal);
        return rules.getOrDefault(new Key(stream, ordinal), new Rule(stream, ordinal, Action.DELIVER, 0));
    }
    public List<Rule> rules() { return rules.values().stream().sorted(Comparator.comparing(Rule::stream).thenComparingLong(Rule::ordinal)).toList(); }
}
