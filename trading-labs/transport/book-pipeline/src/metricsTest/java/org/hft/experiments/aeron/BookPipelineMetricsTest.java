package org.hft.experiments.aeron;

import org.agrona.concurrent.UnsafeBuffer;
import org.hft.experiments.pipeline.*;
import org.hft.experiments.orderbook.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
class BookPipelineMetricsTest {
    private BookPipelineBenchmark.Config config(AeronBookPipeline.Transport transport, AeronBookPipeline.Mode mode,
                                                BookPipelineBenchmark.Instrumentation instrumentation, int count) {
        return new BookPipelineBenchmark.Config(transport, mode, instrumentation, count, 0, 1, -1, -1, -1, 10_000);
    }

    @Test void bothInstrumentationModesPreserveReplayAndSegmentIntervalsTelescopePerMessage() throws Exception {
        for (var transport : AeronBookPipeline.Transport.values())
            for (var mode : AeronBookPipeline.Mode.values())
                for (var instrumentation : BookPipelineBenchmark.Instrumentation.values()) {
                    var result = BookPipelineBenchmark.run(config(transport, mode, instrumentation, 800));
                    assertEquals(800, result.received()); assertEquals(800, result.applied());
                    assertEquals(801, result.bookResult().expectedSequence());
                    assertTrue(result.throughput() > 0);
                    assertEquals(BookReconstructor.State.SYNCED, result.bookResult().state());
                    for (long[] samples : result.samples.values()) {
                        assertEquals(800, samples.length);
                        assertTrue(Arrays.stream(samples).allMatch(n -> n >= 0));
                    }
                    if (instrumentation == BookPipelineBenchmark.Instrumentation.E2E)
                        assertEquals(Set.of("e2e", "scheduled_e2e"), result.samples.keySet());
                    else for (int index = 0; index < 800; index++) {
                        long sum = 0;
                        for (var entry : result.samples.entrySet())
                            if (!entry.getKey().equals("e2e") && !entry.getKey().equals("scheduled_e2e")) sum += entry.getValue()[index];
                        assertEquals(result.samples.get("e2e")[index], sum);
                    }
                }
    }

    @Test void measuredSequenceAndErrorPolicyMatchesReadableReconstructor() throws Exception {
        for (var mode : AeronBookPipeline.Mode.values()) {
            for (int fault = 0; fault < 4; fault++) {
                var codec = new L3Codec();
                var frames = new ArrayList<byte[]>();
                for (var event : DeterministicFeed.events(1)) {
                    byte[] bytes = new byte[L3Codec.FRAME_BYTES];
                    codec.encode(new UnsafeBuffer(bytes), 0, event);
                    frames.add(bytes);
                }
                if (fault == 0) frames.set(1, frames.get(0)); // duplicate
                if (fault == 1) frames.set(1, frames.get(2)); // gap
                if (fault == 2) frames.set(1, new byte[]{1, 2, 3});
                if (fault == 3) codec.encode(new UnsafeBuffer(frames.get(1)), 0,
                        new L3Codec.Event(2, new BookEvent.Execute(1, 11)));
                var readable = new BookReconstructor(1);
                frames.forEach(bytes -> readable.onFrame(new UnsafeBuffer(bytes), 0, bytes.length));
                var result = BookPipelineBenchmark.runFrames(config(AeronBookPipeline.Transport.IPC, mode,
                        BookPipelineBenchmark.Instrumentation.SEGMENTS, 8), frames, () -> { });
                assertEquals(readable.result().state(), result.bookResult().state());
                assertEquals(readable.result().expectedSequence(), result.bookResult().expectedSequence());
                assertEquals(readable.result().snapshot(), result.bookResult().snapshot());
                assertEquals(readable.result().checksum(), result.bookResult().checksum());
                assertEquals(8, result.received()); assertEquals(1, result.applied());
            }
        }
    }

    @Test void startupFailureStopsPeersBeforeGateOpens() {
        var frames = Collections.nCopies(8, new byte[L3Codec.FRAME_BYTES]);
        assertThrows(IllegalStateException.class, () -> BookPipelineBenchmark.runFrames(
                config(AeronBookPipeline.Transport.IPC, AeronBookPipeline.Mode.SPSC,
                        BookPipelineBenchmark.Instrumentation.E2E, 8), frames,
                () -> { throw new IllegalStateException("Injected receiver startup failure"); }));
        assertTrue(Thread.getAllStackTraces().keySet().stream()
                .noneMatch(t -> t.isAlive() && t.getName().startsWith("BookMetrics")));
    }

    @Test void exactNearestRankPercentilesAndConfigurationValidation() {
        assertEquals(3, BookPipelineBenchmark.percentile(new long[]{1, 2, 3, 4, 5}, .5));
        assertEquals(5, BookPipelineBenchmark.percentile(new long[]{1, 2, 3, 4, 5}, .999));
        assertThrows(IllegalArgumentException.class, () -> config(AeronBookPipeline.Transport.IPC,
                AeronBookPipeline.Mode.SPSC, BookPipelineBenchmark.Instrumentation.E2E, 9));
    }
}
