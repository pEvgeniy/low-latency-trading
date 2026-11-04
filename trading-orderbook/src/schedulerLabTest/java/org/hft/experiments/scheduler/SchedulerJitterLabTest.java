package org.hft.experiments.scheduler;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SchedulerJitterLabTest {
    @Test
    void nearestRankMatchesKnownDistributionAndBoundaries() {
        long[] samples = new long[50_000];
        for (int i = 0; i < samples.length; i++) {
            samples[i] = i + 1;
        }
        assertEquals(25_000, SchedulerJitterLab.percentile(samples, 50));
        assertEquals(49_500, SchedulerJitterLab.percentile(samples, 99));
        assertEquals(49_950, SchedulerJitterLab.percentile(samples, 99.9));
        assertEquals(50_000, SchedulerJitterLab.percentile(samples, 100));
        assertEquals(1, SchedulerJitterLab.percentile(samples, 0.001));
        assertEquals(7, SchedulerJitterLab.percentile(new long[]{7}, 99.9));
        assertEquals(0, SchedulerJitterLab.percentile(new long[]{0, 0, 10}, 50));
    }

    @Test
    void rejectsUndefinedPercentiles() {
        assertThrows(IllegalArgumentException.class,
                () -> SchedulerJitterLab.percentile(new long[0], 50));
        for (double p : new double[]{0, -1, 101, Double.NaN, Double.POSITIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class,
                    () -> SchedulerJitterLab.percentile(new long[]{1}, p));
        }
    }

    @Test
    void validatesModeBeforeStartingMeasurement() {
        assertTrue(SchedulerJitterLab.parseMode(new String[]{"spin"}));
        assertFalse(SchedulerJitterLab.parseMode(new String[]{"park"}));
        for (String[] args : new String[][]{{}, {"yield"}, {"SPIN"}, {"spin", "park"}}) {
            assertThrows(IllegalArgumentException.class, () -> SchedulerJitterLab.main(args));
        }
    }
}
