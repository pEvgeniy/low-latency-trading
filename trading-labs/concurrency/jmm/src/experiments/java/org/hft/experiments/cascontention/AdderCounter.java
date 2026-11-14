package org.hft.experiments.cascontention;

import java.util.concurrent.atomic.LongAdder;

public final class AdderCounter implements Counter {
    private final LongAdder value = new LongAdder();

    @Override
    public long increment() {
        value.increment();
        return 0; // Internal retries are not observable through this API.
    }

    @Override
    public long value() {
        return value.sum();
    }
}
