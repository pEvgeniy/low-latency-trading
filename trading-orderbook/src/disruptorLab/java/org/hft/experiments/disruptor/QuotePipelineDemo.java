package org.hft.experiments.disruptor;

import org.hft.marketdata.disruptor.QuotePipeline;
import org.hft.marketdata.disruptor.QuotePublisher;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Executable wiring with synthetic sources; all processing lives in src/main/java. */
public final class QuotePipelineDemo {
    private QuotePipelineDemo() { }

    public static void main(String[] args) throws Exception {
        Path directory = Path.of(args.length == 0 ? "build/quote-journals" : args[0]);
        Files.createDirectories(directory);
        Path journal = directory.resolve("quotes-" + System.currentTimeMillis() + ".bin");
        var pipeline = new QuotePipeline(journal, Duration.ofSeconds(30));
        var failure = new AtomicReference<Throwable>();
        Thread[] sources = new Thread[QuotePipeline.SOURCES];
        try (pipeline) {
            for (int i = 0; i < sources.length; i++) {
                int source = i;
                QuotePublisher publisher = pipeline.publisher(source);
                sources[i] = new Thread(() -> {
                    try {
                        for (int n = 0; n < 10_000 && failure.get() == null; n++) {
                            long bid = 10_000 + source * 2L + n % 100;
                            publisher.publish(bid, bid + 1);
                        }
                    } catch (Throwable ex) { failure.compareAndSet(null, ex); }
                }, "quote-source-" + source);
                sources[i].start();
            }
            for (Thread source : sources) {
                source.join(TimeUnit.SECONDS.toMillis(30));
                if (source.isAlive()) throw new IllegalStateException("Quote source timeout");
            }
            if (failure.get() != null) throw new IllegalStateException("Quote source failed", failure.get());
        } finally {
            for (Thread source : sources) if (source != null) source.interrupt();
            for (Thread source : sources) {
                if (source != null) source.join(TimeUnit.SECONDS.toMillis(5));
            }
        }
        System.out.println("Journal: " + journal.toAbsolutePath());
        System.out.println(pipeline.result());
    }
}
