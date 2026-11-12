package org.hft.experiments.matching;

/** Ordered internal facts. No FIX/OUCH/ITCH dependencies or claims about real feed publication ordering. */
public sealed interface MatchingEvent {
    long eventId();
    record Accepted(long eventId, MatchingCommand.NewOrder command, MatchingOrder order) implements MatchingEvent { }
    record Rested(long eventId, MatchingOrder order) implements MatchingEvent { }
    record Traded(long eventId, Trade trade, MatchingOrder restingAfter, MatchingOrder aggressorAfter) implements MatchingEvent { }
    record Canceled(long eventId, MatchingCommand.CancelOrder command, MatchingOrder before, MatchingOrder after) implements MatchingEvent { }
    record Replaced(long eventId, MatchingCommand.ReplaceOrder command, MatchingOrder before,
                    MatchingOrder after, boolean priorityRetained) implements MatchingEvent { }
}
