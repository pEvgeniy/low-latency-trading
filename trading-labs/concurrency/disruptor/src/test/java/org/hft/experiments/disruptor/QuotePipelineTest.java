package org.hft.experiments.disruptor;

import com.lmax.disruptor.InsufficientCapacityException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
class QuotePipelineTest {
    @Test void twoProducersMulticastAcrossManyWraps() throws Exception {
        var result = DisruptorExperiment.run(10_000, 100_000, null);
        assertArrayEquals(new long[]{220_000, 220_000, 220_000}, result.counts());
    }

    @ParameterizedTest(name = "blocked handler {0} retains slot zero")
    @ValueSource(ints = {0, 1, 2})
    void slowConsumerGatingAndRecovery(int blockedHandler) throws Exception {
        var gate = new QuotePipeline.Gate(blockedHandler);
        var pipeline = new QuotePipeline(0, 2048, null, gate);
        try {
            pipeline.publish(0, 0);
            assertTrue(gate.entered.await(10, TimeUnit.SECONDS));
            // A processor acknowledges only after onEvent returns (and may acknowledge a batch).
            assertEquals(-1, pipeline.sequence(pipeline.handlers[blockedHandler]));
            if (blockedHandler != 0) pipeline.await(() -> pipeline.sequence(pipeline.journal) >= 0);
            if (blockedHandler != 1) pipeline.await(() -> pipeline.sequence(pipeline.validation) >= 0);
            assertEquals(-1, pipeline.sequence(pipeline.strategy));

            // Exactly the remaining capacity is claimable while sequence zero is held.
            for (int i = 1; i < QuotePipeline.CAPACITY; i++) pipeline.publish(0, i);
            assertEquals(1023, pipeline.ring.getCursor());
            assertEquals(0, pipeline.ring.remainingCapacity());
            // A deterministic capacity check, not a sleep-based "producer seems blocked" check.
            for (int i = 0; i < 100; i++) {
                assertThrows(InsufficientCapacityException.class, pipeline.ring::tryNext);
            }
            assertEquals(1023, pipeline.ring.getCursor());
            if (blockedHandler != 0) pipeline.await(() -> pipeline.sequence(pipeline.journal) == 1023);
            if (blockedHandler != 1) pipeline.await(() -> pipeline.sequence(pipeline.validation) == 1023);
            // Payload of the held slot has not been overwritten; no writer owns it now.
            QuoteEvent held = pipeline.ring.get(0);
            assertEquals(0, held.producerId);
            assertEquals(0, held.localSequence);
            assertEquals(0, held.bid);
            assertEquals(1, held.ask);
            if (blockedHandler != 2) {
                // Separate entry marker catches an early call even before acknowledgement.
                assertEquals(-1, gate.strategyEntered.get());
                assertEquals(-1, pipeline.sequence(pipeline.strategy));
            }
            gate.release.countDown();
            pipeline.drain(1024);
            // Reuse every slot once more, now from the second producer.
            for (int i = 0; i < 1024; i++) pipeline.publish(1, i);
            pipeline.drain(2048);
            pipeline.checkRunning();
        } finally { pipeline.close(); }
        for (var handler : pipeline.handlers) {
            assertEquals(2048, handler.count);
            assertArrayEquals(new long[]{1024, 1024}, handler.next);
        }
        assertNull(pipeline.failure.get());
    }

    @Test void invalidPayloadIsPropagatedAndWorkersStop() throws Exception {
        var pipeline = new QuotePipeline(0, 1, null, null);
        try {
            long sequence = pipeline.ring.tryNext();
            QuoteEvent event = pipeline.ring.get(sequence);
            event.producerId = 0;
            event.localSequence = 0;
            event.bid = 10;
            event.ask = 10;
            pipeline.ring.publish(sequence);
            assertThrows(IllegalStateException.class, () -> pipeline.drain(1));
            assertNotNull(pipeline.failure.get());
        } finally { pipeline.close(); }
        for (Thread thread : pipeline.consumers) assertFalse(thread.isAlive());
    }
}
