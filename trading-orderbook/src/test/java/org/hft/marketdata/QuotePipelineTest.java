package org.hft.marketdata;

import org.hft.marketdata.disruptor.JournalHandler;
import org.hft.marketdata.disruptor.QuoteEvent;
import org.hft.marketdata.disruptor.QuotePipeline;
import org.hft.marketdata.disruptor.QuotePublisher;
import org.hft.marketdata.disruptor.ValidationHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class QuotePipelineTest {
    @TempDir Path directory;

    @Test void concurrentQuotesAreJournaledAndDrainedBeforeReturningResult() throws Exception {
        Path file = directory.resolve("quotes.bin");
        var pipeline = new QuotePipeline(file, Duration.ofSeconds(10));
        var failure = new AtomicReference<Throwable>();
        Thread[] producers = new Thread[2];
        try (pipeline) {
            assertThrows(IllegalStateException.class, pipeline::result);
            for (int p = 0; p < 2; p++) {
                QuotePublisher publisher = pipeline.publisher(p);
                int source = p;
                producers[p] = new Thread(() -> {
                    try {
                        for (int n = 0; n < 2048; n++) {
                            long bid = 100 + source * 10L + n;
                            publisher.publish(bid, bid + 1);
                        }
                    } catch (Throwable ex) { failure.set(ex); }
                });
                producers[p].start();
            }
            for (Thread producer : producers) {
                producer.join(10_000);
                assertFalse(producer.isAlive());
            }
            assertNull(failure.get());
        } finally {
            for (Thread producer : producers) if (producer != null) producer.interrupt();
            for (Thread producer : producers) if (producer != null) producer.join(1000);
        }
        assertEquals(4096, pipeline.result().processed());
        assertEquals(4096, pipeline.result().journaled());
        assertEquals(0, pipeline.result().rejected());
        var bytes = ByteBuffer.wrap(Files.readAllBytes(file)).order(ByteOrder.BIG_ENDIAN);
        assertEquals(4096 * JournalHandler.RECORD_BYTES, bytes.remaining());
        long[] next = new long[2];
        for (long sequence = 0; sequence < 4096; sequence++) {
            assertEquals(sequence, bytes.getLong());
            int source = Math.toIntExact(bytes.getLong());
            long local = bytes.getLong();
            assertEquals(next[source]++, local);
            long bid = bytes.getLong();
            assertEquals(100 + source * 10L + local, bid);
            assertEquals(bid + 1, bytes.getLong());
        }
        assertArrayEquals(new long[]{2048, 2048}, next);
        assertThrows(IllegalStateException.class, () -> pipeline.publisher(0).publish(10, 11));
    }

    @Test void invalidQuoteIsJournaledButCannotChangeStrategyState() throws Exception {
        var pipeline = new QuotePipeline(directory.resolve("rejections.bin"), Duration.ofSeconds(10));
        try (pipeline) {
            pipeline.publisher(0).publish(100, 101);
            pipeline.publisher(1).publish(103, 104);
            pipeline.publisher(1).publish(999, 900);
        }
        var result = pipeline.result();
        assertEquals(3, result.journaled());
        assertEquals(3, result.processed());
        assertEquals(1, result.rejected());
        assertEquals(1, result.crossedQuotes());
        assertEquals(103, result.bestBid());
        assertEquals(101, result.bestAsk());
    }

    @Test void existingJournalIsNeverOverwritten() throws Exception {
        Path file = directory.resolve("existing.bin");
        Files.writeString(file, "previous session");
        assertThrows(java.nio.file.FileAlreadyExistsException.class,
                () -> new QuotePipeline(file, Duration.ofSeconds(10)));
        assertEquals("previous session", Files.readString(file));
    }

    @Test void emptyPipelineClosesAndCloseIsIdempotent() throws Exception {
        var pipeline = new QuotePipeline(directory.resolve("empty.bin"), Duration.ofSeconds(10));
        pipeline.close();
        pipeline.close();
        assertEquals(0, pipeline.result().journaled());
        assertEquals(0, pipeline.result().processed());
    }

    @Test void closeStopsAnActivePublisherAndDrainsItsAdmittedEvents() throws Exception {
        Path file = directory.resolve("closing.bin");
        var pipeline = new QuotePipeline(file, Duration.ofSeconds(10));
        var started = new java.util.concurrent.CountDownLatch(1);
        var stopped = new AtomicReference<Throwable>();
        Thread producer = new Thread(() -> {
            try {
                var publisher = pipeline.publisher(0);
                publisher.publish(100, 101);
                started.countDown();
                for (;;) publisher.publish(100, 101);
            } catch (Throwable ex) { stopped.set(ex); }
        });
        producer.start();
        try {
            assertTrue(started.await(10, java.util.concurrent.TimeUnit.SECONDS));
            pipeline.close();
            producer.join(10_000);
            assertFalse(producer.isAlive());
            assertInstanceOf(IllegalStateException.class, stopped.get());
            var result = pipeline.result();
            assertTrue(result.processed() > 0);
            assertEquals(result.journaled(), result.processed());
            assertEquals(result.journaled() * JournalHandler.RECORD_BYTES, Files.size(file));
        } finally {
            producer.interrupt();
            pipeline.close();
            producer.join(1000);
        }
    }

    @Test void sequenceGapFailsValidationRatherThanSilentlyRebasing() {
        var validation = new ValidationHandler(2, QuotePipeline.CAPACITY);
        var event = new QuoteEvent();
        event.producerId = 0;
        event.localSequence = 1;
        event.bid = 100;
        event.ask = 101;
        assertThrows(IllegalStateException.class, () -> validation.onEvent(event, 0, true));
        event.localSequence = 0;
        validation.onEvent(event, 0, true);
        assertTrue(validation.accepted(0));
    }
}
