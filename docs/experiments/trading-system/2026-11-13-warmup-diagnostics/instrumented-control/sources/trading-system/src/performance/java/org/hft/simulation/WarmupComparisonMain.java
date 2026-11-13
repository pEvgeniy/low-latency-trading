package org.hft.simulation;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** Same trace and fresh business state on every repetition, keeping only the JVM alive. */
public final class WarmupComparisonMain {
    public static void main(String[] args) throws Exception {
        var config = BenchmarkConfiguration.parse(args);
        run(config, SimulationConfiguration.Policy.valueOf(args[10]),
                Integer.getInteger("llt.prewarmRounds", 0), Integer.getInteger("llt.measurementRepeats", 1));
    }

    static void run(BenchmarkConfiguration config, SimulationConfiguration.Policy policy, int prewarm, int repeats) throws Exception {
        if (config.mode() != BenchmarkConfiguration.Mode.DIRECT || config.workload() != BenchmarkConfiguration.Workload.W2
                || config.profile() != BenchmarkConfiguration.Profile.CAPACITY || prewarm < 0 || prewarm > 20
                || repeats < 1 || repeats > 20) throw new IllegalArgumentException("bounded DIRECT/W2/CAPACITY experiment only");
        Files.createDirectories(config.output());
        var sequence = new StringBuilder("phase,index,elapsed_nanos,allocated_bytes,checksum\n");
        String expected = null;
        for (int i = 0; i < prewarm + repeats; i++) {
            String phase = i < prewarm ? "prewarm" : "measurement";
            int index = i < prewarm ? i : i - prewarm;
            Path output = config.output().resolve(phase + "-" + index);
            Files.createDirectory(output);
            var sameState = new BenchmarkConfiguration(config.mode(), config.workload(), config.profile(), config.rate(),
                    config.count(), config.warmup(), config.capacity(), config.seed(), config.probes(), output);
            try (var mode = new DirectMode(policy)) {
                var metrics = new BenchmarkRunner(sameState, mode).run();
                var p = new Properties();
                try (var reader = Files.newBufferedReader(output.resolve("summary.properties"))) { p.load(reader); }
                String checksum = p.getProperty("checksum");
                if (expected == null) expected = checksum;
                if (!expected.equals(checksum)) throw new IllegalStateException("fresh-state checksum differs");
                sequence.append(phase).append(',').append(index).append(',').append(metrics.elapsedNanos).append(',')
                        .append(metrics.allocatedBytes).append(',').append(checksum).append('\n');
                Files.writeString(config.output().resolve("sequence.csv"), sequence);
                System.out.println(phase + " " + index + " PASS elapsedNanos=" + metrics.elapsedNanos);
            }
        }
    }
}
