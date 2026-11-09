package org.hft.benchmarks.sbe;

import org.agrona.DirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;
import org.hft.experiments.sbe.SbeMarketCodec;
import org.hft.sbe.generated.v0.MarketEventDecoder;
import org.openjdk.jmh.annotations.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.TimeUnit;

/** One op = eight body reads and checksum. Header/value validation is excluded from BOTH body methods. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
@Threads(1)
public class SbeDecodeBenchmark {
    private static final int COUNT = 256;
    private UnsafeBuffer bodies, frames;
    private MarketEventDecoder decoder;
    private SbeMarketCodec codec;
    private int index;

    @Setup(Level.Trial)
    public void setup() {
        bodies = new UnsafeBuffer(ByteBuffer.allocateDirect(COUNT * 40));
        frames = new UnsafeBuffer(ByteBuffer.allocateDirect(COUNT * 48));
        decoder = new MarketEventDecoder();
        codec = new SbeMarketCodec();
        for (int i = 0; i < COUNT; i++) {
            long seq = i + 1, timestamp = 987654321L - 7L*i, id = 1000L + 3L*i, price = 10000L + i;
            int quantity = i + 10;
            byte side = (byte) (i % 2 + 1);
            codec.encode(frames, i * 48, seq, timestamp, id, price, quantity, (byte)1, side, (short)0);
            // Both body benchmarks read the SAME 40-byte corpus with the SAME buffer implementation.
            bodies.putBytes(i * 40, frames, i * 48 + 8, 40);
            long expected = seq + timestamp + id + price + quantity + 1 + side;
            if (manual(bodies, i * 40) != expected || generated(i * 40) != expected)
                throw new IllegalStateException("Body checksum mismatch");
            codec.validateHeader(frames, i * 48, 48);
        }
    }

    @Benchmark
    public long manual40Body() { return manual(bodies, (index++ & (COUNT - 1)) * 40); }

    @Benchmark
    public long sbe40Body() { return generated((index++ & (COUNT - 1)) * 40); }

    @Benchmark
    public int sbeHeaderValidationOnly() {
        int offset = (index++ & (COUNT - 1)) * 48;
        codec.validateHeader(frames, offset, 48); // includes bounded frame/header checks, no body access
        return offset;
    }

    private long generated(int offset) {
        decoder.wrap(bodies, offset, 40, 0); // known body contract; transport/header work excluded
        return decoder.sequence() + decoder.timestamp() + decoder.orderId() + decoder.priceTicks()
                + decoder.quantity() + decoder.eventType() + decoder.side() + decoder.reserved();
    }

    private static long manual(DirectBuffer b, int o) {
        return b.getLong(o, ByteOrder.BIG_ENDIAN) + b.getLong(o + 8, ByteOrder.BIG_ENDIAN)
                + b.getLong(o + 16, ByteOrder.BIG_ENDIAN) + b.getLong(o + 24, ByteOrder.BIG_ENDIAN)
                + b.getInt(o + 32, ByteOrder.BIG_ENDIAN) + b.getByte(o + 36) + b.getByte(o + 37)
                + b.getShort(o + 38, ByteOrder.BIG_ENDIAN);
    }
}
