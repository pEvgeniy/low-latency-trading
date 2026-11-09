package org.hft.benchmarks;

import java.util.Random;
import java.util.concurrent.TimeUnit;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;

/** One JMH operation is a complete indexed traversal, returning a primitive checksum. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Fork(3)
@Threads(1)
public class MemoryLocalityBenchmark {
    private static final long SEED = 20_261_017;

    @Param({"262144", "4194304", "16777216"})
    public int size;

    private int[] data;
    private int[] sequentialIndices;
    private int[] randomIndices;

    @Setup(Level.Trial)
    public void setup() {
        data = new int[size];
        sequentialIndices = new int[size];
        randomIndices = new int[size];
        for (int i = 0; i < size; i++) {
            data[i] = i;
            sequentialIndices[i] = i;
            randomIndices[i] = i;
        }
        Random random = new Random(SEED);
        // Fisher-Yates: swapping a permutation preserves exactly one occurrence per index.
        for (int i = size - 1; i > 0; i--) {
            int other = random.nextInt(i + 1);
            int value = randomIndices[i];
            randomIndices[i] = randomIndices[other];
            randomIndices[other] = value;
        }
        long expected = (long) size * (size - 1) / 2;
        if (sequentialAccess() != expected || randomAccess() != expected) {
            throw new IllegalStateException("both traversals must sum every data element once");
        }
    }

    @Benchmark
    public long sequentialAccess() {
        int[] values = data;
        int[] indices = sequentialIndices;
        long sum = 0;
        for (int index : indices) {
            sum += values[index];
        }
        return sum;
    }

    @Benchmark
    public long randomAccess() {
        int[] values = data;
        int[] indices = randomIndices;
        long sum = 0;
        for (int index : indices) {
            sum += values[index];
        }
        return sum;
    }
}
