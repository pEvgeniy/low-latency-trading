package org.hft.simulation;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class PerformanceTest {
    @TempDir Path temp;
    @Test void ringFullDoesNotOverwriteAndPublicationPreservesOrder() throws Exception {
        var ring = new PerformanceRing<Long>(2);
        assertTrue(ring.offer(1L)); assertTrue(ring.offer(2L)); assertFalse(ring.offer(3L));
        assertEquals(1L, ring.poll()); assertTrue(ring.offer(3L)); assertEquals(2L, ring.poll()); assertEquals(3L, ring.poll()); assertNull(ring.poll());
        var failure = new AtomicReference<Throwable>();
        var producer = new Thread(() -> {
            try { for (long i = 0; i < 100_000; i++) while (!ring.offer(i)) Thread.onSpinWait(); }
            catch (Throwable e) { failure.set(e); }
        }); producer.setDaemon(true); producer.start();
        long deadline = System.nanoTime() + 10_000_000_000L;
        for (long i = 0; i < 100_000; i++) {
            Long actual;
            while ((actual = ring.poll()) == null) { if (System.nanoTime() > deadline) fail("handoff timeout"); Thread.onSpinWait(); }
            assertEquals(i, actual);
        }
        producer.join(1000); assertFalse(producer.isAlive()); assertNull(failure.get());
    }
    @Test void openLoopScheduleDoesNotDependOnConsumer() {
        var c = config(BenchmarkConfiguration.Mode.DIRECT, BenchmarkConfiguration.Workload.W1, "schedule");
        assertEquals(10_000, c.arrival(0, 1)); assertEquals(20_000, c.arrival(0, 2));
    }
    private BenchmarkConfiguration config(BenchmarkConfiguration.Mode mode, BenchmarkConfiguration.Workload workload, String name) {
        return new BenchmarkConfiguration(mode, workload, BenchmarkConfiguration.Profile.CAPACITY, 100_000, 48, 8, 8, 24, true, temp.resolve(name));
    }
    @Test void allWorkloadsAndTransportsHaveExactDrainAndRealTrading() throws Exception {
        for (var workload : BenchmarkConfiguration.Workload.values()) {
            for (var transport : BenchmarkConfiguration.Mode.values()) {
                var c = config(transport, workload, transport + "-" + workload); Files.createDirectories(c.output());
                try (BenchmarkMode mode = switch (transport) {
                    case DIRECT -> new DirectMode(SimulationConfiguration.Policy.FIFO);
                    case SPSC -> new SpscMode(c.capacity(), SimulationConfiguration.Policy.FIFO);
                    case AERON_IPC -> new AeronIpcMode(c.output(), SimulationConfiguration.Policy.FIFO);
                }) {
                    var metrics = new BenchmarkRunner(c, mode).run();
                    assertEquals(metrics.orders, metrics.completed);
                    if (workload == BenchmarkConfiguration.Workload.W2) assertTrue(metrics.orders > 0);
                    if (workload == BenchmarkConfiguration.Workload.W3) assertTrue(metrics.fills > 0, transport + " must execute own quotes");
                    assertTrue(Files.readString(c.output().resolve("summary.properties")).contains("correctness=PASS"));
                }
            }
        }
    }
    @Test void wireRoundTripAndMalformedMessages() throws Exception {
        var exchange = new BenchmarkExchange(SimulationConfiguration.Policy.FIFO);
        var request = new BenchmarkExchange.Request(1, 0, -1, null);
        assertEquals(request, BenchmarkWire.request(BenchmarkWire.request(request)));
        var response = exchange.process(request, false);
        assertEquals(response, BenchmarkWire.response(BenchmarkWire.response(response)));
        var authority = exchange.authority(); assertEquals(authority, BenchmarkWire.authority(BenchmarkWire.authority(authority)));
        assertThrows(java.io.IOException.class, () -> BenchmarkWire.request(new byte[2]));
        var bytes = BenchmarkWire.response(response);
        assertThrows(java.io.IOException.class, () -> BenchmarkWire.response(Arrays.copyOf(bytes, bytes.length - 1)));
        assertThrows(java.io.IOException.class, () -> BenchmarkWire.response(Arrays.copyOf(bytes, bytes.length + 1)));
    }
    @Test void definitelyNotSentNeverBecomesAnExchangeOrder() throws Exception {
        var direct = new DirectMode(SimulationConfiguration.Policy.FIFO);
        BenchmarkMode rejecting = new BenchmarkMode() {
            public boolean offer(BenchmarkExchange.Request r) { return r.order() == null && direct.offer(r); }
            public int poll(java.util.function.Consumer<BenchmarkExchange.Response> sink) { return direct.poll(sink); }
            public int occupancy() { return direct.occupancy(); }
            public long fullAttempts() { return 0; }
            public BenchmarkExchange.Authority authority() { return direct.authority(); }
            public void close() { }
        };
        var c = config(BenchmarkConfiguration.Mode.DIRECT, BenchmarkConfiguration.Workload.W2, "rejecting"); Files.createDirectories(c.output());
        var metrics = new BenchmarkRunner(c, rejecting).run();
        assertEquals(c.count(), metrics.notSent); assertEquals(0, metrics.orders); assertEquals(0, metrics.fills);
    }
    @Test void sameAcceptedOrderEntryTraceHasSameAuthorityAcrossTransports() throws Exception {
        var hashes = new HashSet<String>();
        for (var transport : BenchmarkConfiguration.Mode.values()) {
            var output = temp.resolve("equivalence-" + transport); Files.createDirectories(output);
            var c = new BenchmarkConfiguration(transport, BenchmarkConfiguration.Workload.W2, BenchmarkConfiguration.Profile.CAPACITY,
                    1000, 16, 4, 128, 24, true, output);
            try (BenchmarkMode mode = switch (transport) {
                case DIRECT -> new DirectMode(SimulationConfiguration.Policy.FIFO);
                case SPSC -> new SpscMode(c.capacity(), SimulationConfiguration.Policy.FIFO);
                case AERON_IPC -> new AeronIpcMode(output, SimulationConfiguration.Policy.FIFO);
            }) {
                var m = new BenchmarkRunner(c, mode).run(); assertEquals(c.count(), m.orders); assertEquals(0, m.notSent); assertEquals(0, m.rejected);
                var p = new Properties(); try (var in = Files.newBufferedReader(output.resolve("summary.properties"))) { p.load(in); } hashes.add(p.getProperty("checksum"));
            }
        }
        assertEquals(1, hashes.size());
    }
    @Test void operationalBucketAccountsForQueueExpiryAndRefusals() throws Exception {
        var output = temp.resolve("operational"); Files.createDirectories(output);
        var c = new BenchmarkConfiguration(BenchmarkConfiguration.Mode.DIRECT, BenchmarkConfiguration.Workload.W2,
                BenchmarkConfiguration.Profile.OPERATIONAL, 100_000, 48, 0, 8, 24, true, output);
        try (var mode = new DirectMode(SimulationConfiguration.Policy.FIFO)) {
            var m = new BenchmarkRunner(c, mode).run();
            assertTrue(m.orders >= 5); assertTrue(m.gatewayMaxQueue > 0); assertTrue(m.notSent > 0);
            assertEquals(c.count(), m.orders + m.rejected + m.notSent);
        }
    }
}
