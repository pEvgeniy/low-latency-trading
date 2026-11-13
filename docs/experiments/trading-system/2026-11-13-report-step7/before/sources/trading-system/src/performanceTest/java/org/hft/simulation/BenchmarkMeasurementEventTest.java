package org.hft.simulation;

import java.nio.file.Path;
import java.nio.file.Files;
import java.util.List;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class BenchmarkMeasurementEventTest {
    @TempDir Path temp;

    @Test void recordingContainsExactlyOneOwnerIntervalPerFreshTrace() throws Exception {
        String previous = System.getProperty("llt.jfrPhase");
        try (var recording = new Recording()) {
            System.setProperty("llt.jfrPhase", "true");
            recording.enable(BenchmarkMeasurementEvent.class);
            recording.start();
            var c = new BenchmarkConfiguration(BenchmarkConfiguration.Mode.DIRECT, BenchmarkConfiguration.Workload.W2,
                    BenchmarkConfiguration.Profile.CAPACITY, 0, 64, 16, 1024, 2402, true, temp.resolve("runs"));
            WarmupComparisonMain.run(c, SimulationConfiguration.Policy.FIFO, 1, 1);
            recording.stop();
            Path file = temp.resolve("test.jfr");
            recording.dump(file);
            var events = RecordingFile.readAllEvents(file).stream()
                    .filter(e -> e.getEventType().getName().equals("org.hft.BenchmarkMeasurement")).toList();
            assertEquals(List.of("prewarm-0", "measurement-0"), events.stream().map(e -> e.getString("run")).toList());
            for (var event : events) {
                assertTrue(event.getLong("measuredElapsedNanos") > 0);
                assertTrue(event.getLong("ownerCpuNanos") >= 0);
                assertTrue(event.getDuration().toNanos() >= event.getLong("measuredElapsedNanos"));
                assertEquals(Thread.currentThread().threadId(), event.getThread().getJavaThreadId());
                assertTrue(Files.readString(c.output().resolve(event.getString("run")).resolve("owner-cpu.properties"))
                        .contains("ownerCpuNanos=" + event.getLong("ownerCpuNanos")));
            }
        } finally {
            if (previous == null) System.clearProperty("llt.jfrPhase"); else System.setProperty("llt.jfrPhase", previous);
        }
    }
}
