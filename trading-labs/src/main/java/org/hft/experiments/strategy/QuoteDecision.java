package org.hft.experiments.strategy;

import java.util.Optional;

public record QuoteDecision(Optional<Quote> bid, Optional<Quote> ask, Reason reason) {
    public enum Reason { QUOTE, STALE, NOT_READY }
    public record Quote(long priceTicks, long quantity) {
        public Quote { if (priceTicks <= 0 || quantity <= 0) throw new IllegalArgumentException("quote"); }
    }
    public QuoteDecision { java.util.Objects.requireNonNull(bid); java.util.Objects.requireNonNull(ask); java.util.Objects.requireNonNull(reason); }
}
