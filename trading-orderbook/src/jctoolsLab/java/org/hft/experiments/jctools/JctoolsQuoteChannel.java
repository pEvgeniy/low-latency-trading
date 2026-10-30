package org.hft.experiments.jctools;

import org.jctools.queues.MpscArrayQueue;

/**
 * Multiple producers, exactly one consumer. Publish the initialized channel safely.
 * Successful offer transfers a reference, without copying its Quote. A failed offer
 * leaves ownership with the producer; retry that same object. No object pooling.
 */
public final class JctoolsQuoteChannel {
    public static final int CAPACITY = 1024;
    private final MpscArrayQueue<Quote> queue = new MpscArrayQueue<>(CAPACITY);

    public boolean offer(Quote quote) { return queue.offer(quote); }

    /** May spin inside the library while an earlier producer is publishing its reference. */
    public Quote poll() { return queue.poll(); }

    /** Null can mean an unpublished head slot; it does not prove the queue is empty. */
    public Quote relaxedPoll() { return queue.relaxedPoll(); }
}
