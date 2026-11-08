package org.hft.experiments.aeron;

import org.agrona.concurrent.UnsafeBuffer;
import org.hft.examples.aeron.MarketDataCodec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import java.nio.ByteOrder;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(value = 30, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class AeronIpcTest {
    @Test void offerDeliversAllFieldsInOrderAndDrains() throws Exception { transfer(AeronIpcLab.Mode.OFFER, false); }
    @Test void claimDeliversAllFieldsInOrderAndDrains() throws Exception { transfer(AeronIpcLab.Mode.CLAIM, false); }
    @Test void offerFillsWindowWhilePollingPausedThenRetriesWithoutGaps() throws Exception { transfer(AeronIpcLab.Mode.OFFER, true); }
    @Test void claimFillsWindowWhilePollingPausedThenRetriesWithoutGaps() throws Exception { transfer(AeronIpcLab.Mode.CLAIM, true); }

    private void transfer(AeronIpcLab.Mode mode, boolean paused) throws Exception {
        var r = AeronIpcLab.run(new AeronIpcLab.Config(mode, 100_000, 0, -1, -1, paused, 20_000));
        assertEquals(100_000, r.sent);
        assertEquals(r.sent, r.received);
        assertEquals(r.received, r.fragments);
        assertTrue(r.maxPayloadLength >= 40);
        assertEquals(0, r.negative[3]);
        assertEquals(0, r.negative[4]);
        if (paused) {
            assertTrue(r.pauseReached);
            assertTrue(r.negative[1] > 0);
            assertTrue(r.pressureLimit - r.pressurePosition < 96);
            System.out.printf("%s pause: BACK_PRESSURED=%d position=%d limit=%d received=%d fragments=%d maxPayload=%d%n",
                    mode, r.negative[1], r.pressurePosition, r.pressureLimit, r.received, r.fragments, r.maxPayloadLength);
        }
    }

    @Test void codecMatchesExistingBigEndianWireAtNonzeroOffset() {
        UnsafeBuffer b = new UnsafeBuffer(new byte[64]);
        MarketDataCodec.encode(b, 7, 2, 123);
        assertEquals(2, b.getLong(7, ByteOrder.BIG_ENDIAN));
        assertEquals(123, b.getLong(15, ByteOrder.BIG_ENDIAN));
        assertEquals(1002, b.getLong(23, ByteOrder.BIG_ENDIAN));
        assertEquals(10002, b.getLong(31, ByteOrder.BIG_ENDIAN));
        assertEquals(3, b.getInt(39, ByteOrder.BIG_ENDIAN));
        assertEquals(1, b.getByte(43));
        assertEquals(1, b.getByte(44));
        assertEquals(0, b.getShort(45, ByteOrder.BIG_ENDIAN));
        assertEquals(123, MarketDataCodec.validate(b, 7, 40, 2, 130));
        MarketDataCodec.encode(b, 7, 3, 123);
        assertEquals(2, b.getByte(44));
        assertEquals(123, MarketDataCodec.validate(b, 7, 40, 3, 130));
    }

    @Test void rejectsEveryCorruptedFieldAndWrongLength() {
        UnsafeBuffer b = new UnsafeBuffer(new byte[40]);
        for (int offset : new int[]{0, 8, 16, 24, 32, 36, 37, 38}) {
            MarketDataCodec.encode(b, 0, 1, 100);
            if (offset == 8) b.putLong(8, 201, ByteOrder.BIG_ENDIAN);
            else b.putByte(offset, (byte) (b.getByte(offset) ^ 1));
            assertThrows(IllegalStateException.class, () -> MarketDataCodec.validate(b, 0, 40, 1, 200));
        }
        MarketDataCodec.encode(b, 0, 1, 100);
        assertThrows(IllegalStateException.class, () -> MarketDataCodec.validate(b, 0, 39, 1, 200));
        assertThrows(IllegalStateException.class, () -> MarketDataCodec.validate(b, 0, 41, 1, 200));
        assertThrows(IllegalStateException.class, () -> MarketDataCodec.validate(b, 0, 40, 2, 200));
    }

    @Test void workerFailurePropagatesAndStopsPeer() {
        assertThrows(IllegalStateException.class, () -> AeronIpcLab.run(
                new AeronIpcLab.Config(AeronIpcLab.Mode.OFFER, 10_000, 0, -1, -1, false, 2_000),
                () -> { throw new IllegalStateException("Injected startup failure"); }));
    }
    @Test void deadlineStopsPacedPublisherAndUndrainedSubscriber() {
        assertThrows(IllegalStateException.class, () -> AeronIpcLab.run(
                new AeronIpcLab.Config(AeronIpcLab.Mode.CLAIM, 10_000, 1, -1, -1, false, 1_000)));
    }
}
