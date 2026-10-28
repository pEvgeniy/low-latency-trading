package org.hft.experiments.disruptor;

/** Owned by a claiming producer, then read-only until all required handlers finish. */
public final class QuoteEvent {
    public long producerId;
    public long localSequence;
    public long bid;
    public long ask;
}
