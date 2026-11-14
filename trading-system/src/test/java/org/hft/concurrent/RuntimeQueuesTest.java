package org.hft.concurrent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import java.util.ArrayList;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class RuntimeQueuesTest {
    @Test void boundedAdmissionNeverOverwritesAcceptedPayloads() {
        var s = new RuntimeSpsc<Integer>(2); var m = new RuntimeMpsc<Integer>(2);
        assertTrue(s.offer(1)); assertTrue(s.offer(2)); assertFalse(s.offer(3));
        assertEquals(1, s.poll()); assertTrue(s.offer(3)); assertEquals(2, s.poll()); assertEquals(3, s.poll()); assertNull(s.poll());
        assertTrue(m.offer(1)); assertTrue(m.offer(2)); assertFalse(m.offer(3));
        assertEquals(1, m.poll()); assertTrue(m.offer(3)); assertEquals(2, m.poll()); assertEquals(3, m.poll()); assertNull(m.poll());
    }
    record Payload(int producer, int sequence, String immutable) { }
    @Test void spscWrapsAndPublishesPayloadInChannelOrder() throws Exception {
        var queue = new RuntimeSpsc<Payload>(8);
        var worker = Executors.newSingleThreadExecutor();
        try {
            var produced = worker.submit(() -> {
                for (int i = 0; i < 20_000; i++) {
                    var payload = new Payload(0, i, "value" + i);
                    while (!queue.offer(payload)) Thread.onSpinWait();
                }
            });
            for (int i = 0; i < 20_000; i++) {
                Payload p; while ((p = queue.poll()) == null) Thread.onSpinWait();
                assertEquals(new Payload(0, i, "value" + i), p);
            }
            produced.get(3, TimeUnit.SECONDS);
        } finally { worker.shutdownNow(); }
    }
    @Test void mpscPreservesEachProducerOrderWithNoDuplicatesAcrossWraps() throws Exception {
        var queue = new RuntimeMpsc<Payload>(8);
        var workers = Executors.newFixedThreadPool(3);
        var tasks = new ArrayList<Future<?>>();
        try {
            for (int p = 0; p < 3; p++) {
                int producer = p;
                tasks.add(workers.submit(() -> {
                    for (int i = 0; i < 5000; i++) {
                        var payload = new Payload(producer, i, "p" + producer + "/" + i);
                        while (!queue.offer(payload)) Thread.onSpinWait();
                    }
                }));
            }
            int[] next = new int[3];
            for (int i = 0; i < 15_000; i++) {
                Payload p; while ((p = queue.poll()) == null) Thread.onSpinWait();
                assertEquals(next[p.producer()]++, p.sequence());
                assertEquals("p" + p.producer() + "/" + p.sequence(), p.immutable());
            }
            for (var task : tasks) task.get(3, TimeUnit.SECONDS);
            assertArrayEquals(new int[]{5000, 5000, 5000}, next);
        } finally { workers.shutdownNow(); }
    }
}
