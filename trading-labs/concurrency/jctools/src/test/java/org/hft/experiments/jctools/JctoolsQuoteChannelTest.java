package org.hft.experiments.jctools;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(70)
class JctoolsQuoteChannelTest {
    @Test @DisplayName("J-001: transfers the same immutable Quote reference")
    void basicReferenceDelivery() {
        var channel = new JctoolsQuoteChannel();
        var quote = new Quote(100, 101);
        assertNull(channel.poll());
        assertTrue(channel.offer(quote));
        assertSame(quote, channel.poll());
        assertEquals(100, quote.bid());
        assertEquals(101, quote.ask());
        assertNull(channel.poll());
        assertThrows(NullPointerException.class, () -> channel.offer(null));
    }

    @Test @DisplayName("J-002/J-003/J-004: 4P x 100000, complete unique ordered delivery, both polls")
    void concurrentDelivery() throws Exception {
        JctoolsExperiment.runFork("correctness");
    }

    @Test @DisplayName("J-005: FULL rejects the reference; retry succeeds after capacity is freed")
    void fullAndRetry() {
        var channel = new JctoolsQuoteChannel();
        Quote[] quotes = new Quote[JctoolsQuoteChannel.CAPACITY];
        for (int i = 0; i < quotes.length; i++) {
            quotes[i] = new Quote(i, i + 1);
            assertTrue(channel.offer(quotes[i]));
        }
        var retry = new Quote(2000, 2001);
        assertFalse(channel.offer(retry));
        assertSame(quotes[0], channel.poll());
        assertTrue(channel.offer(retry));
        for (int i = 1; i < quotes.length; i++) assertSame(quotes[i], channel.poll());
        assertSame(retry, channel.poll());
        assertNull(channel.poll());
    }

    @ParameterizedTest(name = "wrap-around, relaxed={0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("J-006: 10000 reference deliveries with repeated physical slot reuse")
    void repeatedWrapAround(boolean relaxed) {
        var channel = new JctoolsQuoteChannel();
        Quote retained = null;
        for (int i = 0; i < 10_000; i++) {
            var quote = new Quote(i, i + 1);
            assertTrue(channel.offer(quote));
            assertSame(quote, poll(channel, relaxed));
            if (i == 0) retained = quote;
        }
        // Reusing a queue slot does not reuse or mutate the previously delivered object.
        assertNotNull(retained);
        assertEquals(0, retained.bid());
        assertEquals(1, retained.ask());
        assertNull(poll(channel, relaxed));
    }

    @ParameterizedTest(name = "completed offers, relaxed={0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("J-008: empty vs completed publication, both polls deliver the same FIFO references")
    void completedOffersContract(boolean relaxed) throws Exception {
        var channel = new JctoolsQuoteChannel();
        assertNull(poll(channel, relaxed));
        Quote[] quotes = new Quote[100];
        for (int i = 0; i < quotes.length; i++) quotes[i] = new Quote(i, i + 1);
        var failure = new AtomicReference<Throwable>();
        Thread producer = new Thread(() -> {
            try {
                for (Quote quote : quotes) {
                    if (!channel.offer(quote)) throw new IllegalStateException("unexpected FULL");
                }
            } catch (Throwable ex) { failure.compareAndSet(null, ex); }
        });
        producer.start();
        try {
            producer.join(10_000);
            assertFalse(producer.isAlive());
            assertNull(failure.get());
            // All offers completed; this is not the internal CAS-to-reference publication interval.
            for (Quote quote : quotes) assertSame(quote, poll(channel, relaxed));
            assertNull(poll(channel, relaxed));
        } finally {
            producer.interrupt();
            producer.join(1000);
            assertFalse(producer.isAlive());
        }
    }

    private static Quote poll(JctoolsQuoteChannel channel, boolean relaxed) {
        return relaxed ? channel.relaxedPoll() : channel.poll();
    }
}
