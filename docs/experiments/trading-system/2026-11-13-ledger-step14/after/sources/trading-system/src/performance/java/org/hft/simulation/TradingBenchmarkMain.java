package org.hft.simulation;

import java.nio.file.*;

public final class TradingBenchmarkMain {
    public static void main(String[] args) throws Exception {
        var config = BenchmarkConfiguration.parse(args);
        var policy = SimulationConfiguration.Policy.valueOf(args[10]);
        Files.createDirectories(config.output());
        try (BenchmarkMode mode = switch (config.mode()) {
            case DIRECT -> new DirectMode(policy);
            case SPSC -> new SpscMode(config.capacity(), policy);
            case AERON_IPC -> new AeronIpcMode(config.output(), policy);
        }) {
            var result = new BenchmarkRunner(config, mode).run();
            System.out.println("PASS " + config.mode() + " " + config.workload() + " consumed=" + result.consumed + " orders=" + result.orders
                    + " fills=" + result.fills + " elapsedNs=" + result.elapsedNanos);
        }
    }
}
