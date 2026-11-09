package org.hft.experiments.pipeline;

import io.aeron.Aeron;
import io.aeron.Publication;
import io.aeron.Subscription;
import io.aeron.driver.MediaDriver;
import io.aeron.logbuffer.FragmentHandler;
import io.aeron.logbuffer.FrameDescriptor;
import org.agrona.concurrent.UnsafeBuffer;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Finite correctness replay in one JVM. Time reads enforce lifecycle deadlines only.
 */
public final class AeronBookPipeline {
    public enum Transport {IPC, UDP}

    public enum Mode {SINGLE_THREAD, SPSC}

    private AeronBookPipeline() {
    }

    public static BookReconstructor.Result run(List<L3Codec.Event> events, Transport transport,
                                               Mode mode, int capacity, Duration timeout) throws Exception {
        var codec = new L3Codec();
        List<byte[]> frames = events.stream().map(event -> {
            byte[] frame = new byte[L3Codec.FRAME_BYTES];
            codec.encode(new UnsafeBuffer(frame), 0, event);
            return frame;
        }).toList();
        return runFrames(frames, transport, mode, capacity, timeout);
    }

    // Also exercises malformed feed input without relaxing the sender codec's contract.
    static BookReconstructor.Result runFrames(List<byte[]> frames, Transport transport,
                                              Mode mode, int capacity, Duration timeout) throws Exception {
        Objects.requireNonNull(transport, "transport");
        Objects.requireNonNull(mode, "mode");
        long budget = timeout.toNanos();
        if (budget <= 0) throw new IllegalArgumentException("timeout");
        if (frames.isEmpty()) throw new IllegalArgumentException("Empty replay");
        var handoff = new EventHandoff(capacity);
        var book = new BookReconstructor(1);
        var failure = new AtomicReference<Throwable>();
        var receiverDone = new AtomicBoolean();
        long deadline = System.nanoTime() + budget;
        try (var driver = MediaDriver.launchEmbedded(new MediaDriver.Context()
                .errorHandler(error -> failure.compareAndSet(null, error)).dirDeleteOnShutdown(true));
             var aeron = Aeron.connect(new Aeron.Context().aeronDirectoryName(driver.aeronDirectoryName())
                     .errorHandler(error -> failure.compareAndSet(null, error)));
             Subscription subscription = aeron.addSubscription(transport == Transport.IPC
                     ? "aeron:ipc" : "aeron:udp?endpoint=127.0.0.1:0", 181)) {
            String channel;
            do {
                check(deadline, failure);
                channel = transport == Transport.IPC ? "aeron:ipc" : subscription.tryResolveChannelEndpointPort();
                if (channel == null) Thread.onSpinWait();
            } while (channel == null);
            try (Publication publication = aeron.addPublication(channel, 181)) {
                for (byte[] frame : frames) {
                    if (frame.length <= 0 || frame.length > publication.maxPayloadLength())
                        throw new IllegalArgumentException("Replay requires unfragmented nonempty frames");
                }
                Thread receiver = worker("L3Receiver", failure, () -> {
                    var codec = new L3Codec();
                    int[] received = {0};
                    FragmentHandler handler = (buffer, offset, length, header) -> {
                        if ((header.flags() & FrameDescriptor.UNFRAGMENTED) != FrameDescriptor.UNFRAGMENTED)
                            throw new IllegalArgumentException("Fragmented L3 frame");
                        if (mode == Mode.SINGLE_THREAD) book.onFrame(buffer, offset, length);
                        else {
                            EventHandoff.Delivery delivery;
                            try {
                                delivery = new EventHandoff.Delivery(codec.decode(buffer, offset, length), null);
                            } catch (RuntimeException error) {
                                delivery = new EventHandoff.Delivery(null, error.toString());
                            }
                            while (!handoff.offer(delivery)) {
                                check(deadline, failure);
                                Thread.onSpinWait();
                            }
                        }
                        received[0]++;
                    };
                    while (received[0] < frames.size()) {
                        check(deadline, failure);
                        if (subscription.poll(handler, 32) == 0) Thread.onSpinWait();
                    }
                    receiverDone.set(true); // publishes the final ready offer before drain checks
                });
                Thread consumer = mode == Mode.SPSC ? worker("L3Book", failure, () -> {
                    while (true) {
                        check(deadline, failure);
                        if (handoff.poll(book)) continue;
                        // An earlier empty observation may race the final receiver publication.
                        if (receiverDone.get() && !handoff.poll(book)) break;
                        Thread.onSpinWait();
                    }
                }) : null;
                receiver.start();
                if (consumer != null) consumer.start();
                try {
                    while (!publication.isConnected()) {
                        check(deadline, failure);
                        Thread.onSpinWait();
                    }
                    for (byte[] frame : frames) {
                        var buffer = new UnsafeBuffer(frame);
                        while (true) {
                            check(deadline, failure);
                            long status = publication.offer(buffer, 0, frame.length);
                            if (status > 0) break;
                            if (status == Publication.CLOSED || status == Publication.MAX_POSITION_EXCEEDED)
                                throw new IllegalStateException("Terminal publication status " + status);
                            Thread.onSpinWait();
                        }
                    }
                    while (receiver.isAlive() || (consumer != null && consumer.isAlive())) {
                        check(deadline, failure);
                        receiver.join(5);
                        if (consumer != null) consumer.join(5);
                    }
                    check(deadline, failure);
                } finally {
                    stopWorkers(receiver, consumer);
                }
            }
        }
        // Thread.join publishes book state; no live book escapes to another thread.
        return book.result();
    }

    private static Thread worker(String name, AtomicReference<Throwable> failure, Runnable action) {
        Thread thread = new Thread(() -> {
            try {
                action.run();
            } catch (Throwable error) {
                failure.compareAndSet(null, error);
            }
        }, name);
        thread.setDaemon(true);
        return thread;
    }

    private static void stopWorkers(Thread receiver, Thread consumer) {
        boolean interrupted = Thread.interrupted();
        long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        receiver.interrupt();
        if (consumer != null) consumer.interrupt();
        try {
            for (Thread thread : consumer == null ? new Thread[]{receiver} : new Thread[]{receiver, consumer}) {
                while (thread.isAlive() && System.nanoTime() - deadline < 0) {
                    try {
                        thread.join(5);
                    } catch (InterruptedException error) {
                        interrupted = true;
                    }
                }
                if (thread.isAlive()) throw new IllegalStateException("Pipeline shutdown timeout");
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private static void check(long deadline, AtomicReference<Throwable> failure) {
        if (failure.get() != null) throw new IllegalStateException("Pipeline worker failed", failure.get());
        if (Thread.currentThread().isInterrupted() || System.nanoTime() - deadline >= 0)
            throw new IllegalStateException("Pipeline deadline/interruption");
    }
}
