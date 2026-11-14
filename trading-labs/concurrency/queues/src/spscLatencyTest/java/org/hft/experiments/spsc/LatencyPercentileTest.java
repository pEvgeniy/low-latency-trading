package org.hft.experiments.spsc;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LatencyPercentileTest {
    @Test
    void usesNearestRankWithoutInterpolationOrIntegerOverflow() {
        long[] values = new long[1_250_000];
        for (int i = 0; i < values.length; i++) values[i] = i + 1;
        assertEquals(625_000, SpscLatencyBenchmark.percentileSorted(values, 50, 100));
        assertEquals(1_125_000, SpscLatencyBenchmark.percentileSorted(values, 90, 100));
        assertEquals(1_237_500, SpscLatencyBenchmark.percentileSorted(values, 99, 100));
        assertEquals(1_248_750, SpscLatencyBenchmark.percentileSorted(values, 999, 1000));
        assertEquals(1_249_875, SpscLatencyBenchmark.percentileSorted(values, 9999, 10000));
        assertEquals(1_250_000, SpscLatencyBenchmark.percentileSorted(values, 1, 1));
        assertEquals(0, SpscLatencyBenchmark.percentileSorted(new long[]{0}, 9999, 10000));
    }

    @Test
    void rejectsUndefinedPercentiles() {
        assertThrows(IllegalArgumentException.class, () -> SpscLatencyBenchmark.percentileSorted(new long[0], 50, 100));
        assertThrows(IllegalArgumentException.class, () -> SpscLatencyBenchmark.percentileSorted(new long[]{1}, 0, 100));
        assertThrows(IllegalArgumentException.class, () -> SpscLatencyBenchmark.percentileSorted(new long[]{1}, 101, 100));
    }
}
