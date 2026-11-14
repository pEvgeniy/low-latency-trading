package org.hft.experiments.cascontention;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class CounterTest {
    @ParameterizedTest
    @ValueSource(strings = {"CasCounter", "AtomicCounter", "AdderCounter"})
    void startsAtZeroAndCountsSequentially(String variant) {
        Counter counter = CasContentionExperiment.counter(variant);
        assertEquals(0, counter.value());
        for (int i = 1; i <= 100; i++) {
            assertEquals(0, counter.increment());
            assertEquals(i, counter.value());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"CasCounter", "AtomicCounter", "AdderCounter"})
    void noLostUpdatesWithDifferentWriterCounts(String variant) throws Exception {
        for (int threads : new int[]{1, 2, 4, 8}) {
            var trial = CasContentionExperiment.run(CasContentionExperiment.counter(variant), threads, 50_000);
            assertEquals((long) threads * 50_000, trial.finalValue());
            assertTrue(trial.elapsedNanos() > 0);
            assertTrue(trial.failedCas() >= 0);
            if (!variant.equals("CasCounter") || threads == 1) assertEquals(0, trial.failedCas());
        }
    }

    @Test
    void propagatesWorkerFailures() {
        Counter broken = new Counter() {
            public long increment() { throw new IllegalStateException("deliberate failure"); }
            public long value() { return 0; }
        };
        var error = assertThrows(IllegalStateException.class,
                () -> CasContentionExperiment.run(broken, 2, 1));
        assertEquals("deliberate failure", error.getCause().getMessage());
    }

    @Test
    void rejectsInvalidWorkload() {
        assertThrows(IllegalArgumentException.class,
                () -> CasContentionExperiment.run(new CasCounter(), 0, 1));
        assertThrows(IllegalArgumentException.class,
                () -> CasContentionExperiment.run(new CasCounter(), 1, 0));
    }
}
