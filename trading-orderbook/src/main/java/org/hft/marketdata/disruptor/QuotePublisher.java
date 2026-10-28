package org.hft.marketdata.disruptor;

/** Source adapter: one publisher belongs to exactly one producer thread. */
public final class QuotePublisher {
    private final QuotePipeline pipeline;
    private final int sourceId;
    private long nextSequence;

    QuotePublisher(QuotePipeline pipeline, int sourceId) {
        this.pipeline = pipeline;
        this.sourceId = sourceId;
    }

    /** Blocks with backpressure; returns after publication, before downstream processing. */
    public void publish(long bid, long ask) throws InterruptedException {
        pipeline.publish(sourceId, nextSequence, bid, ask);
        nextSequence++;
    }
}
