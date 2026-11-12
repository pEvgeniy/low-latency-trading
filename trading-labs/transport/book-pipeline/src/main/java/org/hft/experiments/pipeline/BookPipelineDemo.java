package org.hft.experiments.pipeline;

import org.hft.experiments.orderbook.OrderBook;
import java.time.Duration;

/** Readable entry point; no benchmark or metric collection. */
public final class BookPipelineDemo {
    private BookPipelineDemo() { }
    public static void main(String[] args) throws Exception {
        var events = DeterministicFeed.events(100);
        var reference = new OrderBook();
        events.forEach(event -> reference.apply(event.change()));
        for (var transport : AeronBookPipeline.Transport.values()) {
            for (var mode : AeronBookPipeline.Mode.values()) {
                var result = AeronBookPipeline.run(events, transport, mode, 16, Duration.ofSeconds(10));
                if (result.state() != BookReconstructor.State.SYNCED
                        || result.expectedSequence() != events.size() + 1L
                        || !result.snapshot().equals(reference.snapshot(Integer.MAX_VALUE))
                        || !result.checksum().equals(reference.checksum()))
                    throw new IllegalStateException("Replay mismatch: " + result);
                System.out.println(transport + " / " + mode + ": replay OK, checksum=" + result.checksum());
            }
        }
    }
}
