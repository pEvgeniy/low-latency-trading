package org.hft.benchmarks;

import java.util.concurrent.TimeUnit;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Group;
import org.openjdk.jmh.annotations.GroupThreads;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;

/** Two independent single-writer volatile counters; one invocation is one increment. */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Fork(3)
@Threads(2)
public class FalseSharingBenchmark {
    public static class AdjacentCounters {
        public volatile long counterA;
        public volatile long counterB;
    }

    public static class FirstCounter {
        public volatile long counterA;
    }

    // Separate inheritance layer: do not assume declaration order determines layout.
    // Verify actual field offsets with JOL on the target JVM before interpreting results.
    public static class CounterPadding extends FirstCounter {
        public long p01, p02, p03, p04, p05, p06, p07, p08;
        public long p09, p10, p11, p12, p13, p14, p15, p16;
    }

    public static class PaddedCounters extends CounterPadding {
        public volatile long counterB;
    }

    // JMH pads its State objects. Dedicated payloads keep that generated padding
    // separate from the layout of the actual two counters being compared.
    @State(Scope.Group)
    public static class AdjacentState {
        public final AdjacentCounters counters = new AdjacentCounters();
    }

    @State(Scope.Group)
    public static class PaddedState {
        public final PaddedCounters counters = new PaddedCounters();
    }

    @Benchmark
    @Group("adjacent")
    @GroupThreads(1)
    public long adjacentA(AdjacentState state) {
        return ++state.counters.counterA;
    }

    @Benchmark
    @Group("adjacent")
    @GroupThreads(1)
    public long adjacentB(AdjacentState state) {
        return ++state.counters.counterB;
    }

    @Benchmark
    @Group("padded")
    @GroupThreads(1)
    public long paddedA(PaddedState state) {
        return ++state.counters.counterA;
    }

    @Benchmark
    @Group("padded")
    @GroupThreads(1)
    public long paddedB(PaddedState state) {
        return ++state.counters.counterB;
    }
}
