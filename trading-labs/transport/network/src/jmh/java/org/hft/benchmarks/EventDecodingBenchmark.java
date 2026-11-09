package org.hft.benchmarks;

import org.hft.experiments.decoding.Event40;
import org.hft.experiments.decoding.FlyweightEventDecoder;
import org.hft.experiments.decoding.PrimitiveEventDecoder;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OperationsPerInvocation;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

import java.nio.ByteBuffer;
import java.util.Random;
import java.util.concurrent.TimeUnit;

/**
 * Decode + consume eight fields, one JMH op per 40-byte event. No domain validation.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
@Threads(1)
public class EventDecodingBenchmark {
    public static final int COUNT = 1024;
    private ByteBuffer heap, direct;
    private PrimitiveEventDecoder primitive;
    private FlyweightEventDecoder flyweight;

    @Setup(Level.Trial)
    public void setup() {
        heap = ByteBuffer.allocate(COUNT * Event40.SIZE);
        direct = ByteBuffer.allocateDirect(heap.capacity());
        primitive = new PrimitiveEventDecoder();
        flyweight = new FlyweightEventDecoder();
        Random random = new Random(20261106);
        for (int i = 0; i < COUNT; i++) {
            long timestamp = random.nextLong();
            long id = random.nextLong(1, Long.MAX_VALUE);
            long price = random.nextLong(1, Long.MAX_VALUE);
            int quantity = random.nextInt(1, Integer.MAX_VALUE);
            byte side = random.nextBoolean() ? Event40.BUY : Event40.SELL;
            int offset = i * Event40.SIZE;
            Event40.encode(heap, offset, i + 1, timestamp, id, price, quantity, Event40.ADD, side, (short) 0);
            Event40.encode(direct, offset, i + 1, timestamp, id, price, quantity, Event40.ADD, side, (short) 0);
            // Independent expected fields, checked outside measurement for all three variants.
            for (ByteBuffer buffer : new ByteBuffer[]{heap, direct}) {
                primitive.decode(buffer, offset);
                if (primitive.sequence() != i + 1 || primitive.timestamp() != timestamp
                        || primitive.orderId() != id || primitive.priceTicks() != price
                        || primitive.quantity() != quantity || primitive.side() != side
                        || primitive.eventType() != Event40.ADD || primitive.reserved() != 0)
                    throw new IllegalStateException("primitive decode mismatch");
            }
            flyweight.wrap(direct, offset);
            if (flyweight.sequence() != i + 1 || flyweight.timestamp() != timestamp
                    || flyweight.orderId() != id || flyweight.priceTicks() != price
                    || flyweight.quantity() != quantity || flyweight.side() != side
                    || flyweight.eventType() != Event40.ADD || flyweight.reserved() != 0)
                throw new IllegalStateException("flyweight decode mismatch");
        }
    }

    @Benchmark
    @OperationsPerInvocation(COUNT)
    public void A_heapPrimitive(Blackhole bh) {
        primitiveBatch(heap, bh);
    }

    @Benchmark
    @OperationsPerInvocation(COUNT)
    public void B_directPrimitive(Blackhole bh) {
        primitiveBatch(direct, bh);
    }

    private void primitiveBatch(ByteBuffer buffer, Blackhole bh) {
        for (int i = 0; i < COUNT; i++) {
            primitive.decode(buffer, i * Event40.SIZE);
            bh.consume(primitive.sequence());
            bh.consume(primitive.timestamp());
            bh.consume(primitive.orderId());
            bh.consume(primitive.priceTicks());
            bh.consume(primitive.quantity());
            bh.consume(primitive.eventType());
            bh.consume(primitive.side());
            bh.consume(primitive.reserved());
        }
    }

    @Benchmark
    @OperationsPerInvocation(COUNT)
    public void C_directFlyweight(Blackhole bh) {
        for (int i = 0; i < COUNT; i++) {
            flyweight.wrap(direct, i * Event40.SIZE);
            bh.consume(flyweight.sequence());
            bh.consume(flyweight.timestamp());
            bh.consume(flyweight.orderId());
            bh.consume(flyweight.priceTicks());
            bh.consume(flyweight.quantity());
            bh.consume(flyweight.eventType());
            bh.consume(flyweight.side());
            bh.consume(flyweight.reserved());
        }
    }
}
