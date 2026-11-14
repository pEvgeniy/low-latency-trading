package org.hft.experiments.udp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import static org.junit.jupiter.api.Assertions.*;

class UdpMarketDataLabTest {
    @Test void wireFormatAndValidation() {
        ByteBuffer b = ByteBuffer.allocate(25);
        UdpMarketDataLab.encode(b, 0x0102030405060708L, -10, 1234, 17);
        assertEquals(24, b.remaining());
        assertEquals(ByteOrder.BIG_ENDIAN, b.order());
        assertEquals(1, b.get(0));
        assertEquals(8, b.get(7));
        assertEquals(-10, b.getLong(8));
        assertEquals(1234, b.getInt(16));
        assertEquals(17, b.getInt(20));
        UdpMarketDataLab.encode(b, 1, -10, 1, 1);
        assertTrue(UdpMarketDataLab.valid(b, 100, 5, 1));
        assertEquals(0, b.position());
        assertFalse(UdpMarketDataLab.valid(b, 100, -11, 1));
        assertFalse(UdpMarketDataLab.valid(b, 100, 2_000_000_000L, 1));
        for (int length : new int[]{0, 23, 25}) {
            b.limit(length);
            assertFalse(UdpMarketDataLab.valid(b, 100, 5, 1));
        }
        for (int offset : new int[]{0, 16, 20}) {
            UdpMarketDataLab.encode(b, 1, 0, 1, 1);
            if (offset == 0) b.putLong(0, 0); else b.putInt(offset, -1);
            assertFalse(UdpMarketDataLab.valid(b, 100, 5, 1));
        }
        UdpMarketDataLab.encode(b, 101, 0, 1, 1);
        assertFalse(UdpMarketDataLab.valid(b, 100, 5, 1));
        assertThrows(IllegalArgumentException.class, () -> UdpMarketDataLab.encode(b, 0, 0, 1, 1));
    }

    @Test void sequenceDistinguishesLateFromDuplicateAndUnresolvedMissing() {
        var m = new UdpMarketDataLab.MetricsCollector(5);
        for (int seq : new int[]{1, 3, 2, 3, 5}) m.record(seq, seq * 10, seq);
        assertEquals(5, m.received);
        assertEquals(4, m.unique);
        assertEquals(1, m.duplicates);
        assertEquals(1, m.outOfOrder);
        assertEquals(2, m.gaps); // Missing observations at arrival of 3 and 5.
        assertEquals(2, m.gapEvents);
        assertTrue(m.seen[2]); // Late arrival fills first hole; gaps remain observations.
        assertFalse(m.seen[4]);
    }

    @Test void nearestRankAndEmptyDistribution() {
        var m = new UdpMarketDataLab.MetricsCollector(1000);
        assertEquals(-1, m.percentile(.5));
        for (int i = 1; i <= 1000; i++) m.record(i, i, i);
        assertEquals(500, m.percentile(.5));
        assertEquals(900, m.percentile(.9));
        assertEquals(990, m.percentile(.99));
        assertEquals(999, m.percentile(.999));
        assertEquals(1000, m.percentile(1));
    }

    @Test @Timeout(15) void loopbackAndMissingFinalPacketTerminate() throws Exception {
        for (int skip : new int[]{0, 500, 1000}) {
            var r = UdpMarketDataLab.run(1000, 10_000, skip, 100);
            assertEquals(skip == 0 ? 1000 : 999, r.control().sent);
            assertEquals(0, r.metrics().invalid);
            assertTrue(r.metrics().unique > 0);
            assertEquals(0, r.metrics().duplicates);
            if (skip != 0) assertFalse(r.metrics().seen[skip]);
            assertTrue(r.metrics().unique <= r.control().sent);
        }
    }

    @Test void invalidCliAndConfigurationFailBeforeWarmup() {
        assertThrows(IllegalArgumentException.class, () -> UdpMarketDataLab.main(new String[]{"Z", "100000"}));
        assertThrows(IllegalArgumentException.class, () -> UdpMarketDataLab.main(new String[]{"A", "0"}));
        assertThrows(IllegalArgumentException.class, () -> UdpMarketDataLab.run(1, -1, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> UdpMarketDataLab.run(1, 1, 0, 1, 0, null));
        assertThrows(IllegalArgumentException.class, () -> UdpDiagnosticsLab.main(new String[]{"0", "100000", "100000"}));
    }

    @Test @Timeout(15) void configuredBufferAndObserverBracketWorkers() throws Exception {
        int[] calls = {0};
        var observer = new UdpMarketDataLab.RunObserver() {
            @Override public void beforeTraffic(int port, int receiveBuffer, int sendBuffer) {
                assertEquals(0, calls[0]++);
                assertTrue(port > 0);
                assertTrue(receiveBuffer > 0);
                assertTrue(sendBuffer > 0);
                assertEquals(2, Thread.getAllStackTraces().keySet().stream().filter(t ->
                        t.isAlive() && (t.getName().equals("FeedGenerator") || t.getName().equals("FeedReceiver"))).count());
            }
            @Override public void afterTraffic() {
                assertEquals(1, calls[0]++);
                assertTrue(Thread.getAllStackTraces().keySet().stream().noneMatch(t ->
                        t.isAlive() && (t.getName().equals("FeedGenerator") || t.getName().equals("FeedReceiver"))));
            }
        };
        var r = UdpMarketDataLab.run(1000, 10_000, 0, 100, 64 * 1024, observer);
        assertEquals(2, calls[0]);
        assertEquals(1000, r.control().sent);
        assertTrue(r.metrics().unique > 0);
        assertEquals(0, r.metrics().invalid);
    }

    @Test @Timeout(10) void observerFailureDoesNotLeaveParkedWorkers() {
        assertThrows(java.io.IOException.class, () -> UdpMarketDataLab.run(1, 1, 0, 1, 65536,
                new UdpMarketDataLab.RunObserver() {
                    public void beforeTraffic(int p, int r, int s) throws java.io.IOException {
                        throw new java.io.IOException("snapshot failed");
                    }
                    public void afterTraffic() { fail("traffic must not start"); }
                }));
        assertTrue(Thread.getAllStackTraces().keySet().stream().noneMatch(t ->
                t.isAlive() && (t.getName().equals("FeedGenerator") || t.getName().equals("FeedReceiver"))));
    }

    @Test @Timeout(20) void readModesDrainAndTerminateWhenFinalDatagramIsMissing() throws Exception {
        for (var mode : UdpMarketDataLab.WaitMode.values()) {
            for (int skip : new int[]{0, 1000}) {
                var result = assertDoesNotThrow(() ->
                        UdpMarketDataLab.run(1000, 10_000, skip, 50, 256 * 1024, null, mode),
                        mode + " skip=" + skip);
                assertEquals(skip == 0 ? 1000 : 999, result.control().sent);
                assertTrue(result.metrics().unique > 0);
                assertEquals(0, result.metrics().invalid);
                assertEquals(0, result.metrics().duplicates);
                assertEquals(0, result.metrics().outOfOrder);
                if (skip != 0) assertFalse(result.metrics().seen[skip]);
                assertTrue(result.control().receiverCpu >= 0);
                assertTrue(result.wallNs() > 0);
                if (mode == UdpMarketDataLab.WaitMode.SPIN) assertTrue(result.control().emptyReads > 0);
                else assertEquals(0, result.control().emptyReads);
                if (mode == UdpMarketDataLab.WaitMode.SELECTOR) {
                    assertTrue(result.control().selectCalls > 0);
                    assertTrue(result.control().readinessEvents > 0);
                    assertTrue(result.control().readinessEvents <= result.control().selectCalls);
                } else assertEquals(0, result.control().selectCalls);
            }
        }
    }

    @Test @Timeout(10) void readModeObserverSeesLiveReceiverBeforeCloseAndCompletedWorkersAfter() throws Exception {
        for (var mode : UdpMarketDataLab.WaitMode.values()) {
            int[] calls = {0};
            UdpMarketDataLab.run(100, 10_000, 0, 20, 256 * 1024, new UdpMarketDataLab.RunObserver() {
                public void beforeTraffic(int p, int r, int s) { assertEquals(0, calls[0]++); }
                public void beforeReceiverClose() {
                    assertEquals(1, calls[0]++);
                    assertEquals(1, Thread.getAllStackTraces().keySet().stream().filter(t ->
                            t.isAlive() && t.getName().equals("FeedReceiver")).count());
                }
                public void afterTraffic() {
                    assertEquals(2, calls[0]++);
                    assertTrue(Thread.getAllStackTraces().keySet().stream().noneMatch(t ->
                            t.isAlive() && t.getName().equals("FeedReceiver")));
                }
            }, mode);
            assertEquals(3, calls[0]);
        }
    }
}
