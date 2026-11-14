package org.hft.simulation;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class TransportHandoffTest {
    @TempDir Path output;
    @Test @Timeout(60) void validatesSequenceAcrossThreadAndProcessBoundaries() throws Exception {
        for (var mode : TransportHandoff.Mode.values()) {
            try (var channel = new TransportHandoff(mode, output)) {
                for (long sequence = 1; sequence <= 1000; sequence++) assertEquals(sequence, channel.roundTrip());
            }
        }
    }
}
