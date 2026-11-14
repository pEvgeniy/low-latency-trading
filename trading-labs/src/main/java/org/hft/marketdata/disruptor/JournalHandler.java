package org.hft.marketdata.disruptor;

import com.lmax.disruptor.EventHandler;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Append-only binary input journal; the pipeline owns its lifetime. */
final class JournalHandler implements EventHandler<QuoteEvent>, AutoCloseable {
    static final int RECORD_BYTES = 5 * Long.BYTES;
    private final FileChannel channel;
    private final ByteBuffer buffer = ByteBuffer.allocateDirect(RECORD_BYTES * 1024)
            .order(ByteOrder.BIG_ENDIAN);
    private long recorded;

    JournalHandler(Path path) throws IOException {
        // Never truncate a previous session or silently append a new sequence space.
        channel = FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    @Override
    public void onEvent(QuoteEvent event, long sequence, boolean endOfBatch) throws IOException {
        if (buffer.remaining() < RECORD_BYTES) flush();
        buffer.putLong(sequence)
                .putLong(event.producerId)
                .putLong(event.localSequence)
                .putLong(event.bid)
                .putLong(event.ask);
        recorded++;
        if (endOfBatch) {
            flush();
            // The processor advances its sequence only after this batch is forced.
            channel.force(false);
        }
    }

    private void flush() throws IOException {
        buffer.flip();
        while (buffer.hasRemaining()) channel.write(buffer);
        buffer.clear();
    }

    long recorded() { return recorded; }

    @Override
    public void close() throws IOException { channel.close(); }
}
