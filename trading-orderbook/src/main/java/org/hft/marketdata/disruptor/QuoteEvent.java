package org.hft.marketdata.disruptor;

/** Ring-owned input. Handlers must not mutate it or retain its reference. */
public final class QuoteEvent {
    public long producerId;
    public long localSequence;
    public long bid;
    public long ask;
}
