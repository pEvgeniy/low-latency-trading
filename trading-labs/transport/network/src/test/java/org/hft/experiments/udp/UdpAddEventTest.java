package org.hft.experiments.udp;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import org.hft.experiments.decoding.Event40;
import org.hft.experiments.orderbook.BookEvent;
import org.hft.experiments.orderbook.Side;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.*;

class UdpAddEventTest {
    @Test @Timeout(10) void existingReceiverDeliversDetachedBookEvents() throws Exception {
        var received = new ArrayList<BookEvent>();
        var result = UdpMarketDataLab.runAddEvents(2, received::add);
        // Receiver join publishes the single-writer list to this test thread.
        assertEquals(2, result.control().sent);
        assertEquals(2, result.metrics().unique);
        assertEquals(0, result.metrics().invalid);
        assertEquals(java.util.List.of(new BookEvent.Add(1, Side.SELL, 10_001, 10),
                new BookEvent.Add(2, Side.BUY, 10_002, 10)), received);
    }

    @Test void invalidDatagramsNeverReachHandler() {
        var received = new ArrayList<BookEvent>();
        var adapter = new UdpAddEventAdapter(received::add);
        var b = ByteBuffer.allocateDirect(41);
        for (int field = 0; field < 10; field++) {
            b.clear().limit(40);
            Event40.encode(b, 0, 1, 100, 7, 123, 20, Event40.ADD, Event40.BUY, (short) 0);
            switch (field) {
                case 0 -> b.putLong(0, 0);
                case 1 -> b.putLong(0, 3); // above expected count
                case 2 -> b.putLong(8, 102); // future
                case 3 -> b.putLong(8, -2_000_000_000L); // expired
                case 4 -> b.putLong(16, 0);
                case 5 -> b.putLong(24, -1);
                case 6 -> b.putInt(32, 0);
                case 7 -> b.put(36, (byte) 2);
                case 8 -> b.put(37, (byte) 0);
                case 9 -> b.putShort(38, (short) 1);
            }
            assertFalse(adapter.dispatch(b, 2, 101, 1), "field=" + field);
        }
        for (int length : new int[]{0, 39, 41}) {
            b.clear().limit(length);
            assertFalse(adapter.dispatch(b, 2, 101, 1));
        }
        assertTrue(received.isEmpty());
        b.clear().limit(40);
        Event40.encode(b, 0, 1, 100, Long.MAX_VALUE, Long.MAX_VALUE, Integer.MAX_VALUE,
                Event40.ADD, Event40.SELL, (short) 0);
        assertTrue(adapter.dispatch(b, 2, 101, 1));
        assertEquals(new BookEvent.Add(Long.MAX_VALUE, Side.SELL, Long.MAX_VALUE, Integer.MAX_VALUE), received.getFirst());
    }
}
