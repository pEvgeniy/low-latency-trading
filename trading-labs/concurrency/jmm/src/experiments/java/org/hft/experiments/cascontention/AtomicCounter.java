package org.hft.experiments.cascontention;

import java.util.concurrent.atomic.AtomicLong;

public final class AtomicCounter implements Counter {
    private final AtomicLong value = new AtomicLong();

    @Override
    public long increment() {
        value.getAndIncrement();
        return 0; // Internal retries are not observable through this API.
    }

    @Override
    public long value() {
        return value.get();
    }
}
