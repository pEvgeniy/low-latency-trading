package org.hft.engine;

import java.nio.file.Path;

public record EngineConfiguration(int queueCapacity, int journalCapacity, int batchSize,
                                  long idleNanos, long shutdownMillis, Path journal) {
    public EngineConfiguration {
        if (queueCapacity < 2 || Integer.bitCount(queueCapacity) != 1
                || journalCapacity < 2 || Integer.bitCount(journalCapacity) != 1
                || batchSize < 1 || batchSize > 4096 || idleNanos < 1 || idleNanos > 1_000_000
                || shutdownMillis < 1 || shutdownMillis > 60_000 || journal == null)
            throw new IllegalArgumentException("runtime configuration");
    }
    public static EngineConfiguration defaults(Path journal) {
        return new EngineConfiguration(1024, 4096, 32, 50_000, 3000, journal);
    }
}
