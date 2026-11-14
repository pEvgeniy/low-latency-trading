package org.hft.simulation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class HistoryGrowthTest {
    @TempDir Path temp;
    @Test void preparedHistoriesAndOneCommandMatchExistingW2AuthorityExactly() throws Exception {
        for (int history : new int[]{0, 4, 16}) {
            var fixture = new HistoryGrowthMain.Fixture(history);
            HistoryGrowthMain.assertSizes(fixture.sizes(), history);
            fixture.cycle(HistoryGrowthMain.command(history));
            HistoryGrowthMain.assertSizes(fixture.sizes(), history + 1);
            byte[] actual = fixture.check();
            var output = temp.resolve("h" + history); Files.createDirectory(output);
            var config = new BenchmarkConfiguration(BenchmarkConfiguration.Mode.DIRECT, BenchmarkConfiguration.Workload.W2,
                    BenchmarkConfiguration.Profile.CAPACITY, 0, 1, history, 1024, 2402, true, output);
            try (var mode = new DirectMode(SimulationConfiguration.Policy.FIFO)) { new BenchmarkRunner(config, mode).run(); }
            assertArrayEquals(Files.readAllBytes(output.resolve("verified-authority.bin")), actual);
        }
    }
    @Test void exclusiveProbeDoesNotDoubleCountNestedAllocations() {
        int outer = HistoryProbe.register("testOuter", 0), inner = HistoryProbe.register("testInner", 1);
        HistoryProbe.start(); HistoryProbe.enter(outer);
        HistoryProbe.sink = new byte[1024];
        HistoryProbe.enter(inner); HistoryProbe.sink = new byte[4096]; HistoryProbe.exit(inner);
        HistoryProbe.exit(outer); String[] rows = HistoryProbe.stop("0,0,test").strip().split("\n");
        assertEquals(2, rows.length);
        long inclusive = Long.parseLong(rows[0].split(",")[8]), exclusive = Long.parseLong(rows[0].split(",")[9]);
        long child = Long.parseLong(rows[1].split(",")[8]);
        assertEquals(inclusive, exclusive + child); assertTrue(child >= 4096); assertTrue(exclusive >= 1024);
    }
}
