package org.hft.experiments.matching.adapters;

import org.hft.experiments.matching.MatchResult;
import java.util.HashMap;
import java.util.Map;

/** One matching-engine epoch, strict ordered batches; exact retry is idempotent. Single owner. */
final class BatchHistory {
    private final Map<Long, MatchResult> applied = new HashMap<>();
    private long nextBatch = 1, nextEvent = 1;
    boolean validate(MatchResult batch) {
        var old = applied.get(batch.batchId());
        if (old != null) {
            if (!old.equals(batch)) throw new IllegalArgumentException("conflicting matching batch replay");
            return false;
        }
        if (batch.batchId() != nextBatch) throw new IllegalArgumentException("matching batch gap");
        Math.incrementExact(batch.batchId());
        long expected = nextEvent;
        for (var event : batch.events()) {
            if (event.eventId() != expected) throw new IllegalArgumentException("matching event gap");
            expected = Math.incrementExact(expected);
        }
        return true;
    }
    void commit(MatchResult batch) {
        applied.put(batch.batchId(), batch);
        nextBatch = batch.batchId() + 1; nextEvent = batch.events().getLast().eventId() + 1;
    }
}
