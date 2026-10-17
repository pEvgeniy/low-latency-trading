package org.hft.benchmarks;

import java.util.concurrent.TimeUnit;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;

/** One operation sums all 10,000 array elements; allocation/filling is outside timing. */
@State(Scope.Thread)
@BenchmarkMode({Mode.Throughput, Mode.AverageTime})
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Fork(3)
@Threads(1)
public class ArraySumBenchmark {
    private int[] values;

    @Setup(Level.Trial)
    public void setup() {
        values = new int[10_000];
        for (int i = 0; i < values.length; i++) {
            values[i] = i;
        }
        // Verify both results outside the measured section, before each trial starts.
        long expected = 49_995_000L;
        if (indexedFor() != expected || enhancedFor() != expected) {
            throw new IllegalStateException("array sum must equal " + expected);
        }
    }

    @Benchmark
    public long indexedFor() {
        long sum = 0;
        for (int i = 0; i < values.length; i++) {
            sum += values[i];
        }
        return sum;
    }

    @Benchmark
    public long enhancedFor() {
        long sum = 0;
        for (int value : values) {
            sum += value;
        }
        return sum;
    }
}
