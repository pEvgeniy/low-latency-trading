package org.hft.experiments.aeron;

import org.agrona.DirectBuffer;
import org.hft.examples.aeron.MarketDataCodec;
import java.nio.ByteOrder;

/** Subscriber-confined. Diagnostic mode observes gaps; it does not recover a business state. */
final class BusinessSequenceValidator {
    private final boolean observeGaps;
    private long expected = 1;
    long missing, gapEvents, firstExpected, firstObserved;

    BusinessSequenceValidator(boolean observeGaps) { this.observeGaps = observeGaps; }

    long validate(DirectBuffer buffer, int offset, int length, long now) {
        if (length != MarketDataCodec.SIZE) throw new IllegalStateException("Expected 40-byte message");
        long actual = buffer.getLong(offset, ByteOrder.BIG_ENDIAN);
        if (actual <= 0) throw new IllegalStateException("Non-positive business sequence");
        // Check all payload fields before advancing any validation state.
        long timestamp = MarketDataCodec.validate(buffer, offset, length, actual, now);
        if (actual < expected) throw new IllegalStateException("Duplicate/out-of-order business sequence");
        if (actual > expected) {
            if (!observeGaps) throw new IllegalStateException("Application gap: expected " + expected + ", got " + actual);
            if (gapEvents == 0) { firstExpected = expected; firstObserved = actual; }
            missing += actual - expected;
            gapEvents++;
        }
        expected = actual + 1;
        return timestamp;
    }
}
