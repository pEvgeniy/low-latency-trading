package org.hft.experiments.tcp;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;

/** Single-owner, fixed-size protocol. Protocol/callback failures are terminal. */
public final class StreamingFrameDecoder {
    public static final int BODY_SIZE = 24;
    public static final int FRAME_SIZE = 4 + BODY_SIZE;

    @FunctionalInterface
    public interface Handler {
        void onFrame(long sequence, long timestamp, int price, int quantity, long decodedAt) throws IOException;
    }

    private final ByteBuffer frame = ByteBuffer.allocate(FRAME_SIZE).order(ByteOrder.BIG_ENDIAN);
    private final Handler handler;
    private int target = 4;
    private boolean ended;

    public StreamingFrameDecoder(Handler handler) {
        this.handler = Objects.requireNonNull(handler);
    }

    /** Consumes the supplied readable range; no slices, message objects or resizing. */
    public void accept(ByteBuffer source) throws IOException {
        if (ended) throw new IllegalStateException("decoder terminated");
        try {
            while (source.hasRemaining()) {
                int bytes = Math.min(source.remaining(), target - frame.position());
                int offset = source.position();
                frame.put(frame.position(), source, offset, bytes);
                frame.position(frame.position() + bytes);
                source.position(offset + bytes);
                if (frame.position() != target) continue;
                if (target == 4) {
                    if (frame.getInt(0) != BODY_SIZE) throw new IOException("body length must be 24");
                    target = FRAME_SIZE;
                } else {
                    long sequence = frame.getLong(4), timestamp = frame.getLong(12);
                    int price = frame.getInt(20), quantity = frame.getInt(24);
                    long decodedAt = System.nanoTime(); // primitives decoded, before validation/callback
                    frame.clear();
                    target = 4;
                    handler.onFrame(sequence, timestamp, price, quantity, decodedAt);
                }
            }
        } catch (IOException | RuntimeException ex) {
            ended = true;
            throw ex;
        }
    }

    public void endOfInput() throws EOFException {
        if (ended) throw new IllegalStateException("decoder terminated");
        ended = true;
        if (frame.position() != 0) throw new EOFException("incomplete frame at EOF: " + frame.position() + " bytes");
    }
}
