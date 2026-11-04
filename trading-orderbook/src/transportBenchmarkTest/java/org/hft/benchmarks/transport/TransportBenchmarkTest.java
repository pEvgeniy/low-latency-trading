package org.hft.benchmarks.transport;

import org.junit.jupiter.api.Test;
import java.util.HashSet;
import static org.junit.jupiter.api.Assertions.*;

class TransportBenchmarkTest {
    @Test void preflightAllTransports() throws Exception { BenchmarkCoordinator.preflight(); }

    @Test void rejectsCorruptionDuplicatesMissingAndOrder() {
        var v = new CorrectnessValidator(2, 8);
        assertThrows(IllegalStateException.class, () -> v.accept(0, 2));
        assertThrows(IllegalStateException.class, () -> v.accept(2L << 32, (2L << 32) + 1));
        assertThrows(IllegalStateException.class, () -> v.accept(1, 2));
        v.accept(0, 1);
        assertThrows(IllegalStateException.class, () -> v.accept(0, 1));
        assertThrows(IllegalStateException.class, v::verify);
    }

    @Test void reproducibleCompletePlan() {
        var plan = TransportBenchmark.plan();
        assertEquals(plan, TransportBenchmark.plan());
        assertEquals(36, new HashSet<>(plan).size());
        assertEquals(32, plan.stream().filter(f -> f.experiment().equals("main")).count());
        assertTrue(plan.subList(0, 32).stream().allMatch(f -> f.batch() == 1));
        assertTrue(plan.subList(32, 36).stream().allMatch(f -> f.experiment().equals("batching")));
    }

    @Test void metricsAreConsistent() throws Exception {
        for (var kind : TransportAdapter.Kind.values()) {
            var r = new BenchmarkCoordinator().run(kind, 2, 100_000, 1);
            assertEquals(100_000, r.consumed());
            assertEquals(50_000, r.workers()[0].sent);
            assertEquals(50_000, r.workers()[1].sent);
            assertTrue(r.elapsed() > 0);
            assertTrue(r.throughput() > 0);
            if (kind == TransportAdapter.Kind.JCTOOLS_ALLOCATING && r.bytes() >= 0)
                assertTrue(r.bytes() >= 100_000L * 16, "published Quotes must allocate");
        }
    }

    @Test void unavailableCounterIsNotZero() {
        assertEquals("UNAVAILABLE", MetricsCollector.value(-1));
        assertEquals(-1, MetricsCollector.delta(-1, 10));
        assertEquals(-1, MetricsCollector.delta(10, -1));
    }

    @Test void timeoutIsFailureAndWorkersAreStopped() {
        assertThrows(Exception.class, () -> new BenchmarkCoordinator().run(
                TransportAdapter.Kind.CUSTOM, 4, 100_000, 1, 0));
        assertTrue(Thread.getAllStackTraces().keySet().stream()
                .noneMatch(t -> t.isAlive() && t.getName().startsWith("transport-")));
    }
}
