package org.hft.simulation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import static org.junit.jupiter.api.Assertions.*;

class WarmupComparisonTest {
    @TempDir Path temp;

    private BenchmarkConfiguration config(Path output) {
        return new BenchmarkConfiguration(BenchmarkConfiguration.Mode.DIRECT, BenchmarkConfiguration.Workload.W2,
                BenchmarkConfiguration.Profile.CAPACITY, 0, 64, 16, 1024, 2402, true, output);
    }

    @Test void freshInstancesMatchOriginalOracleAndWindowsPartitionTheWholeMeasurement() throws Exception {
        var original = config(temp.resolve("original"));
        Files.createDirectory(original.output());
        try (var mode = new DirectMode(SimulationConfiguration.Policy.FIFO)) { new BenchmarkRunner(original, mode).run(); }
        byte[] authority = Files.readAllBytes(original.output().resolve("verified-authority.bin"));
        String previous = System.getProperty("llt.windowEvents");
        try {
            System.setProperty("llt.windowEvents", "20"); // Last partial window must include the final drain.
            var c = config(temp.resolve("comparison"));
            WarmupComparisonMain.run(c, SimulationConfiguration.Policy.FIFO, 1, 2);
            for (String phase : new String[]{"prewarm-0", "measurement-0", "measurement-1"}) {
                var output = c.output().resolve(phase);
                assertArrayEquals(authority, Files.readAllBytes(output.resolve("verified-authority.bin")));
                var properties = new Properties();
                try (var reader = Files.newBufferedReader(output.resolve("summary.properties"))) { properties.load(reader); }
                assertEquals("64", properties.getProperty("ordersCompleted"));
                assertEquals("16", properties.getProperty("warmupFills"));
                var rows = Files.readAllLines(output.resolve("windows.csv"));
                assertEquals(5, rows.size());
                long elapsed = 0, allocated = 0, gc = 0;
                int expectedStart = 0;
                for (int i = 1; i < rows.size(); i++) {
                    var values = rows.get(i).split(",");
                    int start = Integer.parseInt(values[0]), end = Integer.parseInt(values[1]);
                    assertEquals(expectedStart, start);
                    assertEquals(Math.min(20, 64 - start), end - start);
                    assertTrue(Long.parseLong(values[2]) > 0);
                    elapsed += Long.parseLong(values[2]); allocated += Long.parseLong(values[3]);
                    gc += Long.parseLong(values[4]); expectedStart = end;
                }
                assertEquals(64, expectedStart);
                assertEquals(Long.parseLong(properties.getProperty("elapsedNanos")), elapsed);
                assertEquals(Long.parseLong(properties.getProperty("tradingOwnerAllocatedBytes")), allocated);
                assertEquals(Long.parseLong(properties.getProperty("gcCount")), gc);
            }
        } finally {
            if (previous == null) System.clearProperty("llt.windowEvents"); else System.setProperty("llt.windowEvents", previous);
        }
    }

    @Test void invalidRepetitionBoundsFailBeforeCreatingRuns() {
        var c = config(temp.resolve("invalid"));
        assertThrows(IllegalArgumentException.class, () -> WarmupComparisonMain.run(c, SimulationConfiguration.Policy.FIFO, -1, 1));
        assertThrows(IllegalArgumentException.class, () -> WarmupComparisonMain.run(c, SimulationConfiguration.Policy.FIFO, 21, 1));
        assertThrows(IllegalArgumentException.class, () -> WarmupComparisonMain.run(c, SimulationConfiguration.Policy.FIFO, 1, 0));
        assertFalse(Files.exists(c.output()));
    }
}
