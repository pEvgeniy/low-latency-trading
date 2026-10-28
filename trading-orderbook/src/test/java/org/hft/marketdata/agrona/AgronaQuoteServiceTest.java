package org.hft.marketdata.agrona;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class AgronaQuoteServiceTest {
    @Test void fourSourcesAreDrainedIntoOneConsumer() throws Exception {
        var service = new AgronaQuoteService(Duration.ofSeconds(10));
        var failure = new AtomicReference<Throwable>();
        Thread[] sources = new Thread[4];
        try (service) {
            assertThrows(IllegalStateException.class, service::summary);
            for (int p = 0; p < sources.length; p++) {
                int source = p;
                sources[p] = new Thread(() -> {
                    try {
                        for (int n = 0; n < 10_000; n++) {
                            long bid = 100 + source + n % 100;
                            service.publish(bid, bid + 3);
                        }
                    } catch (Throwable ex) { failure.compareAndSet(null, ex); }
                });
                sources[p].start();
            }
            for (Thread source : sources) {
                source.join(Duration.ofSeconds(10));
                assertFalse(source.isAlive());
            }
            assertNull(failure.get());
        } finally {
            for (Thread source : sources) if (source != null) source.interrupt();
            for (Thread source : sources) if (source != null) source.join(1000);
        }
        var summary = service.summary();
        assertEquals(40_000, summary.received());
        assertEquals(0, summary.rejected());
        assertTrue(summary.quoteChanges() > 0);
        assertEquals(summary.lastBid() + 3, summary.lastAsk());
        assertThrows(IllegalStateException.class, () -> service.publish(100, 101));
    }

    @Test void rejectsInvalidPricesAndKeepsLastValidQuote() throws Exception {
        var service = new AgronaQuoteService(Duration.ofSeconds(10));
        try (service) {
            service.publish(100, 105);
            service.publish(100, 105);
            service.publish(0, 1);
            service.publish(110, 109);
            service.publish(100, 100);
        }
        assertEquals(new AgronaQuoteService.Summary(5, 3, 1, 100, 105), service.summary());
    }

    @Test void closeStopsActiveProducerAndDrainsEverySuccessfulPublication() throws Exception {
        var service = new AgronaQuoteService(Duration.ofSeconds(10));
        var started = new CountDownLatch(1);
        var published = new AtomicLong();
        var stopped = new AtomicReference<Throwable>();
        Thread source = new Thread(() -> {
            try {
                for (;;) {
                    service.publish(100, 102);
                    published.incrementAndGet();
                    started.countDown();
                }
            } catch (Throwable ex) { stopped.set(ex); }
        });
        source.start();
        try {
            assertTrue(started.await(10, TimeUnit.SECONDS));
            service.close();
            source.join(Duration.ofSeconds(10));
            assertFalse(source.isAlive());
            assertInstanceOf(IllegalStateException.class, stopped.get());
            assertEquals(published.get(), service.summary().received());
            assertTrue(published.get() > 0);
        } finally {
            source.interrupt();
            service.close();
            source.join(1000);
        }
    }

    @Test void interruptedPublisherDoesNotEnqueueAnything() throws Exception {
        var service = new AgronaQuoteService(Duration.ofSeconds(10));
        try (service) {
            Thread.currentThread().interrupt();
            try {
                assertThrows(InterruptedException.class, () -> service.publish(100, 101));
            } finally { Thread.interrupted(); }
        }
        assertEquals(0, service.summary().received());
    }

    @Test void emptyCloseIsIdempotent() throws Exception {
        var service = new AgronaQuoteService(Duration.ofSeconds(10));
        service.close();
        service.close();
        assertEquals(new AgronaQuoteService.Summary(0, 0, 0, 0, 0), service.summary());
    }
}
