package org.hft.experiments.cascontention;

/** Increment-only experiment; long overflow follows Java wraparound semantics. */
public interface Counter {
    /** Adds one and returns the number of unsuccessful CAS attempts for this call. */
    long increment();

    /** Exact after all writers have joined; AdderCounter is not a concurrent snapshot. */
    long value();
}
