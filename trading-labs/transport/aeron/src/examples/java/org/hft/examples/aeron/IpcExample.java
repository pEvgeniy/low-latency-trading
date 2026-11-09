package org.hft.examples.aeron;

import io.aeron.Aeron;
import io.aeron.Publication;
import io.aeron.Subscription;
import io.aeron.driver.MediaDriver;
import io.aeron.logbuffer.BufferClaim;
import io.aeron.logbuffer.FragmentHandler;
import io.aeron.logbuffer.FrameDescriptor;
import org.agrona.concurrent.UnsafeBuffer;
import java.nio.ByteBuffer;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Read this before the lab: one embedded driver, two workers, no measurement infrastructure. */
public final class IpcExample {
    private IpcExample() { }

    public static void main(String[] args) throws Exception {
        boolean claim = args.length > 0 && args[0].equals("CLAIM");
        int count = 10_000;
        AtomicReference<Throwable> failure = new AtomicReference<>();
        try (MediaDriver driver = MediaDriver.launchEmbedded(new MediaDriver.Context().dirDeleteOnShutdown(true));
             Aeron aeron = Aeron.connect(new Aeron.Context().aeronDirectoryName(driver.aeronDirectoryName()));
             Subscription subscription = aeron.addSubscription("aeron:ipc", 16);
             Publication publication = aeron.addPublication("aeron:ipc", 16)) {
            if (MarketDataCodec.SIZE > publication.maxPayloadLength()) throw new IllegalStateException("Fragmentation");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            Thread subscriber = new Thread(() -> {
                try {
                    long[] next = {1};
                    FragmentHandler handler = (buffer, offset, length, header) -> {
                        if ((header.flags() & FrameDescriptor.UNFRAGMENTED) != FrameDescriptor.UNFRAGMENTED)
                            throw new IllegalStateException("Fragmented message");
                        MarketDataCodec.validate(buffer, offset, length, next[0], System.nanoTime());
                        next[0]++;
                    };
                    while (next[0] <= count) {
                        check(deadline, failure);
                        if (subscription.poll(handler, 32) == 0) Thread.onSpinWait();
                    }
                } catch (Throwable e) { failure.compareAndSet(null, e); }
            }, "AeronSubscriber");
            Thread publisher = new Thread(() -> {
                try {
                    UnsafeBuffer buffer = new UnsafeBuffer(ByteBuffer.allocateDirect(MarketDataCodec.SIZE));
                    BufferClaim bufferClaim = new BufferClaim(); // reused, thread-confined
                    while (!publication.isConnected()) { check(deadline, failure); Thread.onSpinWait(); }
                    for (long sequence = 1; sequence <= count; sequence++) {
                        long timestamp = System.nanoTime();
                        if (!claim) MarketDataCodec.encode(buffer, 0, sequence, timestamp);
                        while (true) {
                            check(deadline, failure);
                            long result = claim ? publication.tryClaim(MarketDataCodec.SIZE, bufferClaim)
                                    : publication.offer(buffer, 0, MarketDataCodec.SIZE);
                            if (result > 0) {
                                if (claim) {
                                    try {
                                        MarketDataCodec.encode(bufferClaim.buffer(), bufferClaim.offset(), sequence, timestamp);
                                    } catch (Throwable e) { bufferClaim.abort(); throw e; }
                                    bufferClaim.commit();
                                }
                                break;
                            }
                            if (result == Publication.CLOSED || result == Publication.MAX_POSITION_EXCEEDED)
                                throw new IllegalStateException("Terminal publication result: " + result);
                            Thread.onSpinWait(); // retry same sequence AND payload
                        }
                    }
                } catch (Throwable e) { failure.compareAndSet(null, e); }
            }, "AeronPublisher");
            subscriber.start();
            publisher.start();
            publisher.join(21_000);
            subscriber.join(21_000); // drain: wait for all accepted messages
            if (publisher.isAlive() || subscriber.isAlive()) throw new IllegalStateException("Worker shutdown timeout");
            if (failure.get() != null) throw new IllegalStateException("IPC failed", failure.get());
            System.out.println("Validated " + count + " messages using " + (claim ? "tryClaim" : "offer"));
        }
    }

    private static void check(long deadline, AtomicReference<Throwable> failure) {
        if (failure.get() != null || Thread.currentThread().isInterrupted() || System.nanoTime() - deadline >= 0)
            throw new IllegalStateException("IPC stopped or deadline exceeded");
    }
}
