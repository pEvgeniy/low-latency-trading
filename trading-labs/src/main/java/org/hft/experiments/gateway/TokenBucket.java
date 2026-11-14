package org.hft.experiments.gateway;

import java.util.Objects;
import java.util.function.LongSupplier;

/** Owner-confined fixed-point bucket. GatewayControl owns it under the risk monitor. */
public final class TokenBucket {
    private static final long TOKEN = 1_000_000_000L;
    private final LongSupplier clock;
    private final long maximum;
    private final long rate;
    private long units;
    private long last;

    public TokenBucket(long capacity, long tokensPerSecond, LongSupplier monotonicNanos) {
        if (capacity <= 0 || tokensPerSecond <= 0) throw new IllegalArgumentException("bucket configuration");
        maximum = Math.multiplyExact(capacity, TOKEN);
        rate = tokensPerSecond; clock = Objects.requireNonNull(monotonicNanos);
        last = clock.getAsLong();
        if (last < 0) throw new IllegalArgumentException("nonnegative monotonic clock required");
        units = maximum;
    }
    public long availableTokens() { refill(); return units / TOKEN; }
    public boolean tryConsume() {
        refill();
        if (units < TOKEN) return false;
        units -= TOKEN; return true;
    }
    private void refill() {
        long now = clock.getAsLong();
        if (now < last) throw new IllegalArgumentException("clock moved backwards");
        long elapsed = now - last, missing = maximum - units;
        // Saturate BEFORE multiplication. Long idle periods cannot overflow or accumulate unlimited bursts.
        long timeToFull = missing / rate + (missing % rate == 0 ? 0 : 1);
        if (elapsed >= timeToFull) units = maximum;
        else units = Math.addExact(units, Math.multiplyExact(elapsed, rate));
        last = now;
    }
}
