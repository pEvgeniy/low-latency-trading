package org.hft.experiments.gateway;

import org.junit.jupiter.api.Test;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

class TokenBucketTest {
    @Test void burstCapacityFiveAndExactTenTokensPerSecondWithFractionalCarry() {
        var clock = new AtomicLong(); var bucket = new TokenBucket(5, 10, clock::get);
        for (int i = 0; i < 5; i++) assertTrue(bucket.tryConsume());
        assertFalse(bucket.tryConsume());
        clock.set(50_000_000); assertEquals(0, bucket.availableTokens());
        clock.set(99_999_999); assertFalse(bucket.tryConsume());
        clock.set(100_000_000); assertTrue(bucket.tryConsume()); assertFalse(bucket.tryConsume());
        clock.set(350_000_000); assertEquals(2, bucket.availableTokens());
        assertTrue(bucket.tryConsume()); assertTrue(bucket.tryConsume()); assertFalse(bucket.tryConsume());
        clock.set(400_000_000); assertTrue(bucket.tryConsume());
    }
    @Test void longIdleSaturatesWithoutOverflowOrUnlimitedBurst() {
        var clock = new AtomicLong(); var bucket = new TokenBucket(5, 10, clock::get);
        for (int i = 0; i < 5; i++) bucket.tryConsume();
        clock.set(Long.MAX_VALUE); assertEquals(5, bucket.availableTokens());
        for (int i = 0; i < 5; i++) assertTrue(bucket.tryConsume());
        assertFalse(bucket.tryConsume());
    }
    @Test void clockMustBeMonotonicAndConfigurationChecked() {
        var clock = new AtomicLong(100); var bucket = new TokenBucket(5, 10, clock::get);
        bucket.tryConsume(); clock.set(99);
        assertThrows(IllegalArgumentException.class, bucket::tryConsume);
        assertThrows(IllegalArgumentException.class, () -> new TokenBucket(0, 10, () -> 0));
        assertThrows(IllegalArgumentException.class, () -> new TokenBucket(5, 0, () -> 0));
        assertThrows(IllegalArgumentException.class, () -> new TokenBucket(5, 10, () -> -1));
        assertThrows(ArithmeticException.class, () -> new TokenBucket(Long.MAX_VALUE, 10, () -> 0));
    }
}
