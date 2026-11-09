package org.hft.experiments.sbe;

import io.aeron.Aeron;
import io.aeron.Publication;
import io.aeron.Subscription;
import io.aeron.driver.MediaDriver;
import io.aeron.logbuffer.FragmentHandler;
import io.aeron.logbuffer.FrameDescriptor;
import org.agrona.concurrent.UnsafeBuffer;
import java.nio.ByteBuffer;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Bounded IPC correctness smoke, not a benchmark. Each worker owns its reusable codec. */
public final class SbeIpcSmoke {
    private SbeIpcSmoke() { }

    public static long run(int count) throws Exception {
        if (count <= 0) throw new IllegalArgumentException("count");
        var failure = new AtomicReference<Throwable>();
        long[] received = {0}; // subscriber writes; main observes only after join
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        try (var driver = MediaDriver.launchEmbedded(new MediaDriver.Context().dirDeleteOnShutdown(true));
             var aeron = Aeron.connect(new Aeron.Context().aeronDirectoryName(driver.aeronDirectoryName())
                     .errorHandler(e -> failure.compareAndSet(null, e)));
             Subscription subscription = aeron.addSubscription("aeron:ipc", 171);
             Publication publication = aeron.addPublication("aeron:ipc", 171)) {
            if (SbeMarketCodec.MESSAGE_BYTES > publication.maxPayloadLength()) throw new IllegalStateException("Fragmentation");
            Thread subscriber = worker("SbeSubscriber", failure, () -> {
                var codec = new SbeMarketCodec();
                SbeMarketCodec.Consumer consumer = (seq, ts, id, price, qty, type, side, reserved) -> {
                    long expected = received[0] + 1;
                    if (seq != expected || ts != seq * 10 || id != seq + 1000 || price != 10000 + seq
                            || qty != (int) (seq % 100 + 1) || type != 1 || side != seq % 2 + 1 || reserved != 0)
                        throw new IllegalStateException("IPC field mismatch at " + expected);
                    received[0]++;
                };
                FragmentHandler handler = (buffer, offset, length, header) -> {
                    if ((header.flags() & FrameDescriptor.UNFRAGMENTED) != FrameDescriptor.UNFRAGMENTED)
                        throw new IllegalStateException("Fragmented SBE event");
                    codec.decode(buffer, offset, length, consumer); // borrowed frame does not escape
                };
                while (received[0] < count) {
                    check(deadline, failure);
                    if (subscription.poll(handler, 32) == 0) Thread.onSpinWait();
                }
            });
            Thread publisher = worker("SbePublisher", failure, () -> {
                var codec = new SbeMarketCodec();
                var buffer = new UnsafeBuffer(ByteBuffer.allocateDirect(SbeMarketCodec.MESSAGE_BYTES));
                while (!publication.isConnected()) { check(deadline, failure); Thread.onSpinWait(); }
                for (long seq = 1; seq <= count; seq++) {
                    int length = codec.encode(buffer, 0, seq, seq * 10, seq + 1000, 10000 + seq,
                            (int) (seq % 100 + 1), (byte) 1, (byte) (seq % 2 + 1), (short) 0);
                    while (true) {
                        check(deadline, failure);
                        long result = publication.offer(buffer, 0, length);
                        if (result > 0) break;
                        if (result == Publication.CLOSED || result == Publication.MAX_POSITION_EXCEEDED)
                            throw new IllegalStateException("Terminal offer " + result);
                        Thread.onSpinWait(); // retry identical buffer; do not advance seq
                    }
                }
            });
            subscriber.start(); publisher.start();
            try {
                while (subscriber.isAlive() || publisher.isAlive()) {
                    check(deadline, failure);
                    publisher.join(10); subscriber.join(10);
                }
                check(deadline, failure);
            } finally {
                publisher.interrupt(); subscriber.interrupt();
                publisher.join(2_000); subscriber.join(2_000);
                if (publisher.isAlive() || subscriber.isAlive()) throw new IllegalStateException("Shutdown timeout");
            }
        }
        if (received[0] != count) throw new IllegalStateException("Incomplete drain");
        return received[0];
    }
    private static Thread worker(String name, AtomicReference<Throwable> failure, Runnable body) {
        Thread thread = new Thread(() -> { try { body.run(); } catch (Throwable e) { failure.compareAndSet(null, e); } }, name);
        thread.setDaemon(true);
        return thread;
    }
    private static void check(long deadline, AtomicReference<Throwable> failure) {
        if (failure.get() != null) throw new IllegalStateException("SBE IPC worker failed", failure.get());
        if (Thread.currentThread().isInterrupted() || System.nanoTime() - deadline >= 0)
            throw new IllegalStateException("SBE IPC deadline/interruption");
    }
    public static void main(String[] args) throws Exception {
        System.out.println("SBE IPC validated " + run(10_000) + " events, 48 bytes/event, reusable codecs/buffers");
    }
}
