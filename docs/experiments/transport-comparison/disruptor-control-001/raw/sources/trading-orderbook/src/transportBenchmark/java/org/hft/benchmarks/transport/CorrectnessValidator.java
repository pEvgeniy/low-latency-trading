package org.hft.benchmarks.transport;

/** Consumer-confined; fail fast. Successful validation establishes zero violations. */
final class CorrectnessValidator {
    final long[] next;
    final long perProducer;
    final long total;
    long consumed;

    CorrectnessValidator(int producers, long messages) {
        if (producers <= 0 || messages <= 0 || messages % producers != 0
                || messages / producers > 0xffff_ffffL) throw new IllegalArgumentException();
        next = new long[producers];
        perProducer = messages / producers;
        total = messages;
    }

    void accept(long bid, long ask) {
        int p = (int) (bid >>> 32);
        long sequence = bid & 0xffff_ffffL;
        if (p < 0 || p >= next.length || sequence >= perProducer || ask != bid + 1)
            throw new IllegalStateException("payload violation: " + bid + "/" + ask);
        if (sequence != next[p])
            throw new IllegalStateException("lost/duplicate/order violation: producer=" + p
                    + " expected=" + next[p] + " actual=" + sequence);
        next[p]++;
        consumed++;
        if ((consumed & 1023) == 0) TransportAdapter.checkInterrupted();
    }

    void verify() {
        if (consumed != total) throw new IllegalStateException("incomplete consumer: " + consumed);
        for (long count : next) if (count != perProducer) throw new IllegalStateException("incomplete producer");
    }
}
