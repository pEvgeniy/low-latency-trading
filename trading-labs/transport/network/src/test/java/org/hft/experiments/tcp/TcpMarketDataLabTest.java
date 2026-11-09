package org.hft.experiments.tcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.WritableByteChannel;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class TcpMarketDataLabTest {
    private static ByteBuffer messages(int count) {
        ByteBuffer all = ByteBuffer.allocate(count * 28), frame = ByteBuffer.allocate(28);
        for (int i = 1; i <= count; i++) {
            TcpMarketDataLab.encode(frame, i, -i, 10_000 + i, i);
            all.put(frame);
        }
        return all.flip();
    }

    @Test void wireContract() {
        ByteBuffer frame = ByteBuffer.allocate(28);
        TcpMarketDataLab.encode(frame, 0x0102030405060708L, -123, 1234, 17);
        assertEquals(28, frame.remaining());
        assertEquals(24, frame.getInt());
        assertEquals(1, frame.get(4));
        assertEquals(8, frame.get(11));
        assertEquals(-123, frame.getLong(12));
        assertEquals(1234, frame.getInt(20));
        assertEquals(17, frame.getInt(24));
    }

    @Test void everyFieldAndOrderSurviveFragmentationAndCoalescing() throws Exception {
        for (int chunk : new int[]{1, 2, 3, 7, 28, 29, 8192, 0}) {
            ByteBuffer input = messages(257);
            int[] received = {0};
            StreamingFrameDecoder decoder = new StreamingFrameDecoder((seq, ts, price, qty, now) -> {
                int expected = ++received[0];
                assertEquals(expected, seq);
                assertEquals(-expected, ts);
                assertEquals(10_000 + expected, price);
                assertEquals(expected, qty);
            });
            Random random = new Random(1302);
            decoder.accept(ByteBuffer.allocate(0));
            while (input.hasRemaining()) {
                int end = Math.min(input.capacity(), input.position() + (chunk == 0 ? 1 + random.nextInt(113) : chunk));
                input.limit(end);
                decoder.accept(input);
                assertEquals(end, input.position());
                input.limit(input.capacity());
            }
            decoder.endOfInput();
            assertEquals(257, received[0], "chunk " + chunk);
            assertThrows(IllegalStateException.class, () -> decoder.accept(input));
        }
    }

    @Test void eofAtEveryByteOffset() throws Exception {
        for (int bytes = 0; bytes <= 56; bytes++) {
            ByteBuffer input = messages(2);
            input.limit(bytes);
            int[] received = {0};
            var decoder = new StreamingFrameDecoder((s, t, p, q, n) -> received[0]++);
            decoder.accept(input);
            assertEquals(bytes / 28, received[0]);
            if (bytes % 28 == 0) decoder.endOfInput();
            else assertThrows(EOFException.class, decoder::endOfInput, "offset " + bytes);
        }
    }

    @Test void invalidLengthsAreTerminalBeforeAnyBody() {
        for (int length : new int[]{Integer.MIN_VALUE, -1, 0, 23, 25, Integer.MAX_VALUE}) {
            var decoder = new StreamingFrameDecoder((s, t, p, q, n) -> fail("unexpected callback"));
            ByteBuffer input = ByteBuffer.allocate(32).putInt(length).put(new byte[28]).flip();
            assertThrows(IOException.class, () -> decoder.accept(input));
            assertEquals(4, input.position());
            assertThrows(IllegalStateException.class, decoder::endOfInput);
        }
    }

    @Test void sequencePayloadAndKnownCountValidationBeforeMetricsMutation() throws Exception {
        var m = new TcpMarketDataLab.Metrics(2, 1000);
        for (long seq : new long[]{0, 2, -1, Long.MAX_VALUE})
            assertThrows(IOException.class, () -> m.onFrame(seq, 0, 1, 1, 1));
        assertThrows(IOException.class, () -> m.onFrame(1, 2, 1, 1, 1));
        assertThrows(IOException.class, () -> m.onFrame(1, 0, 1, 1, 1001));
        assertThrows(IOException.class, () -> m.onFrame(1, 0, 0, 1, 1));
        assertThrows(IOException.class, () -> m.onFrame(1, 0, 1, 0, 1));
        assertEquals(0, m.received);
        m.onFrame(1, -10, 1, 1, 10);
        assertThrows(IOException.class, () -> m.onFrame(1, 0, 1, 1, 1));
        assertThrows(IOException.class, m::finish); // clean frame boundary != complete session
        m.onFrame(2, 0, 1, 1, 30);
        m.finish();
        assertThrows(IOException.class, () -> m.onFrame(3, 0, 1, 1, 1));
        assertEquals(2, m.received);
        assertEquals(20, m.percentile(.5));
        assertEquals(30, m.percentile(1));
    }

    @Test void callbackFailureTerminatesDecoder() {
        var decoder = new StreamingFrameDecoder((s, t, p, q, n) -> { throw new IOException("bad sequence"); });
        ByteBuffer input = messages(2);
        assertThrows(IOException.class, () -> decoder.accept(input));
        assertEquals(28, input.position());
        assertThrows(IllegalStateException.class, () -> decoder.accept(input));
    }

    @Test @Timeout(5) void partialAndZeroWritesPreserveAllBytes() throws Exception {
        for (int size : new int[]{1, 2, 3, 7, 100}) {
            ByteBuffer expected = messages(9), actual = ByteBuffer.allocate(expected.remaining());
            WritableByteChannel sink = new WritableByteChannel() {
                int calls;
                public int write(ByteBuffer src) {
                    if (++calls % 3 == 0) return 0;
                    int n = Math.min(size, src.remaining());
                    for (int i = 0; i < n; i++) actual.put(src.get());
                    return n;
                }
                public boolean isOpen() { return true; }
                public void close() { }
            };
            TcpMarketDataLab.writeFully(sink, expected);
            assertFalse(expected.hasRemaining());
            assertEquals(messages(9), actual.flip());
        }
    }

    @Test @Timeout(15) void blockingLoopbackCompletesWithBothNagleSettings() throws Exception {
        for (boolean noDelay : new boolean[]{true, false}) {
            var result = TcpMarketDataLab.run(1000, 10_000, noDelay);
            assertEquals(1000, result.control().sent);
            assertEquals(1000, result.metrics().received);
            assertTrue(result.metrics().percentile(.5) >= 0);
        }
    }

    @Test void invalidConfiguration() {
        assertThrows(IllegalArgumentException.class, () -> TcpMarketDataLab.run(0, 1, true));
        assertThrows(IllegalArgumentException.class, () -> TcpMarketDataLab.run(1, 0, true));
        assertThrows(IllegalArgumentException.class, () -> TcpMarketDataLab.main(new String[]{"1", "100000", "invalid"}));
    }
}
