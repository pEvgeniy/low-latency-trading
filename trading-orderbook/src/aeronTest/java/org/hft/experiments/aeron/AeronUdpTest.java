package org.hft.experiments.aeron;

import org.agrona.concurrent.UnsafeBuffer;
import org.hft.examples.aeron.MarketDataCodec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import java.nio.ByteOrder;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(value = 30, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class AeronUdpTest {
    private AeronIpcLab.Config config(int count, int rate) {
        return new AeronIpcLab.Config(AeronIpcLab.Mode.OFFER, count, rate, -1, -1, false, 20_000);
    }
    @Test void reliableUdpDrainsUnpacedWithoutGaps() throws Exception {
        var r = AeronIpcLab.runUdp(config(100_000, 0), 0);
        assertEquals(100_000, r.sent);
        assertEquals(r.sent, r.received);
        assertEquals(r.received, r.fragments);
        assertEquals(0, r.applicationGapEvents);
        assertEquals(0, r.applicationMissing);
        assertEquals(0L, r.driverAfter.get("ERRORS"));
        assertTrue(r.driverDelta.get("BYTES_SENT") > 0);
        assertTrue(r.driverDelta.get("BYTES_RECEIVED") > 0);
    }
    @Test void reliableUdpDrainsAt100K() throws Exception {
        var r = AeronIpcLab.runUdp(config(20_000, 100_000), 0);
        assertEquals(20_000, r.received);
        assertEquals(0, r.applicationMissing);
    }
    @Test void applicationGapIsDetectedAlthoughTransportHasNoLoss() throws Exception {
        // Small paced stream avoids incidental socket pressure; skip a business ID, not a UDP packet.
        var r = AeronIpcLab.runUdp(config(100, 1_000), 50);
        assertEquals(99, r.sent);
        assertEquals(99, r.received);
        assertEquals(99, r.fragments);
        assertEquals(1, r.applicationMissing);
        assertEquals(1, r.applicationGapEvents);
        assertEquals(50, r.firstGapExpected);
        assertEquals(51, r.firstGapObserved);
        for (String key : new String[]{"ERRORS", "INVALID_PACKETS", "NAK_MESSAGES_SENT",
                "NAK_MESSAGES_RECEIVED", "RETRANSMITS_SENT", "RETRANSMITTED_BYTES", "LOSS_GAP_FILLS"}) {
            assertEquals(0L, r.driverAfter.get(key), key);
        }
        assertEquals(0, r.lossReportEntries);
        assertEquals(0, r.lossObservations);
        System.out.printf("Application gap: expected=%d observed=%d missing=%d received=%d; transport NAK/retransmit/loss-report=0%n",
                r.firstGapExpected, r.firstGapObserved, r.applicationMissing, r.received);
    }
    @Test void strictValidatorRejectsBusinessGapWithoutAdvancingState() {
        var validator = new BusinessSequenceValidator(false);
        var buffer = new UnsafeBuffer(new byte[40]);
        MarketDataCodec.encode(buffer, 0, 1, 100);
        validator.validate(buffer, 0, 40, 200);
        MarketDataCodec.encode(buffer, 0, 3, 100);
        var e = assertThrows(IllegalStateException.class, () -> validator.validate(buffer, 0, 40, 200));
        assertTrue(e.getMessage().contains("expected 2, got 3"));
        MarketDataCodec.encode(buffer, 0, 2, 100);
        assertEquals(100, validator.validate(buffer, 0, 40, 200));
    }
    @Test void diagnosticValidatorRejectsCorruptionDuplicatesAndOutOfOrder() {
        var validator = new BusinessSequenceValidator(true);
        var buffer = new UnsafeBuffer(new byte[40]);
        MarketDataCodec.encode(buffer, 0, 2, 100);
        buffer.putInt(32, -1, ByteOrder.BIG_ENDIAN);
        assertThrows(IllegalStateException.class, () -> validator.validate(buffer, 0, 40, 200));
        assertEquals(0, validator.missing);
        MarketDataCodec.encode(buffer, 0, 1, 100);
        validator.validate(buffer, 0, 40, 200);
        assertThrows(IllegalStateException.class, () -> validator.validate(buffer, 0, 40, 200));
        MarketDataCodec.encode(buffer, 0, 3, 100);
        validator.validate(buffer, 0, 40, 200);
        assertEquals(1, validator.missing);
        MarketDataCodec.encode(buffer, 0, 2, 100);
        assertThrows(IllegalStateException.class, () -> validator.validate(buffer, 0, 40, 200));
    }
}
