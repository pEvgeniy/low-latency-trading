package org.hft.marketdata.agrona;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

/** Example wiring. A real feed adapter would decode an update and call service.publish(bid, ask). */
public final class AgronaQuotesDemo {
    private AgronaQuotesDemo() { }

    public static void main(String[] args) throws Exception {
        var service = new AgronaQuoteService(Duration.ofSeconds(10));
        var failure = new AtomicReference<Throwable>();
        Thread[] sources = new Thread[4];
        try (service) {
            for (int i = 0; i < sources.length; i++) {
                int source = i;
                sources[i] = new Thread(() -> {
                    try {
                        for (int n = 0; n < 10_000 && failure.get() == null; n++) {
                            long bid = 10_000 + source + n % 100;
                            long spread = 1 + n % 3;
                            service.publish(bid, bid + spread);
                        }
                    } catch (Throwable ex) { failure.compareAndSet(null, ex); }
                }, "quote-feed-" + source);
                sources[i].start();
            }
            for (Thread source : sources) {
                source.join(Duration.ofSeconds(10));
                if (source.isAlive()) throw new IllegalStateException("Source timeout");
            }
            if (failure.get() != null) throw new IllegalStateException("Source failed", failure.get());
        } finally {
            for (Thread source : sources) if (source != null) source.interrupt();
            for (Thread source : sources) if (source != null) source.join(1000);
        }
        System.out.println("4 sources -> Agrona MPSC channel -> one quote consumer");
        System.out.println(service.summary());
    }
}
