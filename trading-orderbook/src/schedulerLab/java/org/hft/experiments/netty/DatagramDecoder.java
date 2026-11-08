package org.hft.experiments.netty;

import io.netty.buffer.ByteBuf;
import java.nio.ByteBuffer;
import java.util.Objects;
import java.util.function.LongSupplier;
import org.hft.experiments.decoding.Event40;

/** Receiver-thread confined. Absolute BIG_ENDIAN reads, relative to readable message start. */
public final class DatagramDecoder {
    private final PrimitiveConsumer consumer;
    private final LongSupplier clock;
    private final long maxAge;
    private final boolean[] seen;
    public long received, invalid, duplicates, outOfOrder, delivered;
    private int high;

    public DatagramDecoder(int count, long maxAge, LongSupplier clock, PrimitiveConsumer consumer) {
        if (count <= 0 || count > 1_000_000 || maxAge <= 0) throw new IllegalArgumentException();
        this.seen = new boolean[count + 1];
        this.maxAge = maxAge;
        this.clock = Objects.requireNonNull(clock);
        this.consumer = Objects.requireNonNull(consumer);
    }

    public void decode(ByteBuf b) {
        if (b.readableBytes() != Event40.SIZE) { invalid++; return; }
        int p = b.readerIndex();
        accept(b.getLong(p), b.getLong(p + 8), b.getLong(p + 16), b.getLong(p + 24),
                b.getInt(p + 32), b.getByte(p + 36), b.getByte(p + 37), b.getShort(p + 38));
    }

    public void decode(ByteBuffer b) {
        if (b.remaining() != Event40.SIZE) { invalid++; return; }
        int p = b.position();
        accept(b.getLong(p), b.getLong(p + 8), b.getLong(p + 16), b.getLong(p + 24),
                b.getInt(p + 32), b.get(p + 36), b.get(p + 37), b.getShort(p + 38));
    }

    private void accept(long seq, long timestamp, long id, long price, int quantity,
                        byte type, byte side, short reserved) {
        long age = clock.getAsLong() - timestamp;
        if (seq <= 0 || seq >= seen.length || age < 0 || age > maxAge || id <= 0 || price <= 0
                || quantity <= 0 || type != Event40.ADD || reserved != 0
                || (side != Event40.BUY && side != Event40.SELL)) { invalid++; return; }
        received++;
        if (seen[(int) seq]) { duplicates++; return; }
        if (seq < high) outOfOrder++;
        // Observation counters advance before dispatch. A consumer failure is terminal; no retry.
        high = Math.max(high, (int) seq);
        seen[(int) seq] = true;
        consumer.accept(seq, timestamp, id, price, quantity, side);
        delivered++;
    }

    public long missing() { return seen.length - 1L - received + duplicates; }
}
