package org.hft.experiments.pipeline;

import io.aeron.Aeron;
import io.aeron.Publication;
import io.aeron.Subscription;
import io.aeron.driver.MediaDriver;
import io.aeron.logbuffer.FragmentHandler;
import io.aeron.logbuffer.FrameDescriptor;
import org.agrona.concurrent.UnsafeBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** Finite correctness delivery. A separate client, subscription, decoder and thread per application. */
final class SbeReplaySmoke {
    private SbeReplaySmoke() { }

    static List<Integer> deliver(String channel, boolean independentDrivers, List<L3Codec.Event> events,
                                 List<Consumer<L3Codec.Event>> applications, Duration timeout) throws Exception {
        Objects.requireNonNull(channel);
        if (events.isEmpty() || applications.isEmpty() || timeout.isNegative() || timeout.isZero()
                || timeout.compareTo(Duration.ofSeconds(60)) > 0) throw new IllegalArgumentException();
        var frames = new ArrayList<byte[]>();
        var encoder = new L3Codec();
        for (var event : events) {
            byte[] frame = new byte[L3Codec.FRAME_BYTES];
            encoder.encode(new UnsafeBuffer(frame), 0, event);
            frames.add(frame);
        }
        long deadline = System.nanoTime() + timeout.toNanos();
        var failure = new AtomicReference<Throwable>();
        var resources = new ArrayList<AutoCloseable>();
        var workers = new ArrayList<Thread>();
        var subscriptions = new ArrayList<Subscription>();
        int[] received = new int[applications.size()];
        try {
            var publisherDriver = driver(resources, failure);
            var publisher = client(resources, publisherDriver, failure);
            for (int i = 0; i < applications.size(); i++) {
                var receiverDriver = independentDrivers ? driver(resources, failure) : publisherDriver;
                var receiver = client(resources, receiverDriver, failure);
                var subscription = receiver.addSubscription(channel, 183);
                resources.add(subscription); subscriptions.add(subscription);
                int index = i;
                var thread = new Thread(() -> {
                    try {
                        var codec = new L3Codec();
                        FragmentHandler handler = (buffer, offset, length, header) -> {
                            if ((header.flags() & FrameDescriptor.UNFRAGMENTED) != FrameDescriptor.UNFRAGMENTED)
                                throw new IllegalStateException("Fragmented smoke message");
                            L3Codec.Event decoded = codec.decode(buffer, offset, length);
                            int next = received[index];
                            if (next >= events.size() || decoded.sequence() != next + 1L || !decoded.equals(events.get(next)))
                                throw new IllegalStateException("Subscriber " + index + " sequence/full-field mismatch at " + next);
                            // Fault injection belongs HERE, after transport/codec verification and before application.
                            applications.get(index).accept(decoded);
                            received[index]++;
                        };
                        while (received[index] < events.size()) {
                            check(deadline, failure);
                            if (subscription.poll(handler, 32) == 0) Thread.onSpinWait();
                        }
                    } catch (Throwable error) { failure.compareAndSet(null, error); }
                }, "SbeSmokeSubscriber-" + i);
                thread.setDaemon(true); workers.add(thread);
            }
            var publication = publisher.addPublication(channel, 183);
            resources.add(publication);
            if (L3Codec.FRAME_BYTES > publication.maxPayloadLength()) throw new IllegalStateException("Fragmentation possible");
            for (var worker : workers) worker.start();
            while (!publication.isConnected() || subscriptions.stream().anyMatch(s -> !s.isConnected())) {
                check(deadline, failure); Thread.onSpinWait();
            }
            var buffer = new UnsafeBuffer();
            for (byte[] frame : frames) {
                buffer.wrap(frame);
                while (true) {
                    check(deadline, failure);
                    long status = publication.offer(buffer, 0, frame.length);
                    if (status > 0) break;
                    if (status == Publication.CLOSED || status == Publication.MAX_POSITION_EXCEEDED)
                        throw new IllegalStateException("Terminal offer " + status);
                    Thread.onSpinWait();
                }
            }
            while (workers.stream().anyMatch(Thread::isAlive)) {
                check(deadline, failure);
                for (var worker : workers) worker.join(5);
            }
            check(deadline, failure);
            return java.util.Arrays.stream(received).boxed().toList(); // observed after join
        } finally {
            try { stop(workers); }
            finally {
                Exception closeFailure = null;
                for (int i = resources.size() - 1; i >= 0; i--) {
                    try { resources.get(i).close(); }
                    catch (Exception error) {
                        if (closeFailure == null) closeFailure = error; else closeFailure.addSuppressed(error);
                    }
                }
                if (closeFailure != null) throw closeFailure;
            }
        }
    }

    private static MediaDriver driver(List<AutoCloseable> resources, AtomicReference<Throwable> failure) {
        var driver = MediaDriver.launchEmbedded(new MediaDriver.Context().dirDeleteOnShutdown(true)
                .errorHandler(error -> failure.compareAndSet(null, error)));
        resources.add(driver); return driver;
    }
    private static Aeron client(List<AutoCloseable> resources, MediaDriver driver, AtomicReference<Throwable> failure) {
        var aeron = Aeron.connect(new Aeron.Context().aeronDirectoryName(driver.aeronDirectoryName())
                .errorHandler(error -> failure.compareAndSet(null, error)));
        resources.add(aeron); return aeron;
    }
    private static void check(long deadline, AtomicReference<Throwable> failure) {
        if (failure.get() != null) throw new IllegalStateException("Smoke worker failed", failure.get());
        if (Thread.currentThread().isInterrupted() || System.nanoTime() - deadline >= 0)
            throw new IllegalStateException("Smoke deadline/interruption");
    }
    private static void stop(List<Thread> workers) {
        boolean interrupted = Thread.interrupted();
        long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        workers.forEach(Thread::interrupt);
        try {
            for (var thread : workers) {
                while (thread.isAlive() && System.nanoTime() - deadline < 0) {
                    try { thread.join(5); } catch (InterruptedException error) { interrupted = true; }
                }
                if (thread.isAlive()) throw new IllegalStateException("Smoke worker shutdown timeout");
            }
        } finally { if (interrupted) Thread.currentThread().interrupt(); }
    }
}
