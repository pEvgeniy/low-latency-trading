package org.hft.experiments.eventstore;

import java.util.Random;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

/** One operation is a complete traversal; report events/s = ops/s * size. */
@State(Scope.Thread)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Threads(1)
@Fork(2)
@Warmup(iterations = 3, time = 500, timeUnit = TimeUnit.MILLISECONDS)
@Measurement(iterations = 5, time = 500, timeUnit = TimeUnit.MILLISECONDS)
public class EventStoreBenchmark {
    @Param({"object", "primitive", "heapPacked", "direct"}) public String variant;
    @Param({"1024", "65536", "1048576"}) public int size;
    private EventStore store;
    private int[] indices;
    private long updatePasses;

    @Setup(Level.Trial) public void setup() {
        store = switch (variant) {
            case "object" -> new ObjectEventStore(size);
            case "primitive" -> new PrimitiveEventStore(size);
            case "heapPacked" -> new HeapPackedEventStore(size);
            case "direct" -> new DirectEventStore(size);
            default -> throw new IllegalArgumentException(variant);
        };
        indices = new int[size];
        for (int i = 0; i < size; i++) {
            store.put(i, i + 1L, 10000L + i, 100L + i, (byte) (i % 5));
            indices[i] = i;
        }
        Random random = new Random(20261103);
        for (int i = size - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            int value = indices[i]; indices[i] = indices[j]; indices[j] = value;
        }
        long expected = 10000L * size + (long) size * (size - 1) / 2;
        if (sequentialScan() != expected || randomAccess() != expected)
            throw new IllegalStateException("invalid scan checksum");
        long fullExpected = 0;
        for (int i = 0; i < size; i++) fullExpected += i + 1L + 10000L + i + 100L + i + i % 5;
        if (fullEventScan() != fullExpected) throw new IllegalStateException("invalid full scan");
    }

    @Benchmark public long sequentialScan() {
        EventStore s = store;
        long sum = 0;
        for (int i = 0; i < size; i++) sum += s.priceTicks(i);
        return sum;
    }

    @Benchmark public long randomAccess() {
        EventStore s = store;
        long sum = 0;
        for (int i : indices) sum += s.priceTicks(i);
        return sum;
    }

    @Benchmark public long fullEventScan() {
        EventStore s = store;
        long sum = 0;
        for (int i = 0; i < size; i++)
            sum += s.orderId(i) + s.priceTicks(i) + s.quantity(i) + s.type(i);
        return sum;
    }

    @Benchmark public long updateWorkload() {
        EventStore s = store;
        updatePasses++;
        long sum = 0;
        for (int i = 0; i < size; i++) {
            long price = s.priceTicks(i) + 1;
            long quantity = s.quantity(i) ^ 1;
            s.put(i, s.orderId(i), price, quantity, s.type(i));
            sum += price + quantity;
        }
        return sum;
    }

    @TearDown(Level.Iteration) public void observeUpdatedState() {
        // Read after the measurement loop as well, making final stored fields observable.
        // Outside timing: verify every record against an independent arithmetic oracle.
        for (int i = 0; i < size; i++) {
            if (store.orderId(i) != i + 1L || store.priceTicks(i) != 10000L + i + updatePasses
                    || store.quantity(i) != ((100L + i) ^ (updatePasses & 1))
                    || store.type(i) != (byte) (i % 5))
                throw new IllegalStateException("corrupt event at " + i);
        }
    }
}
