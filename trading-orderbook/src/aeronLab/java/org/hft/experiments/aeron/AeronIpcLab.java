package org.hft.experiments.aeron;

import io.aeron.Aeron;
import io.aeron.Publication;
import io.aeron.Subscription;
import io.aeron.driver.MediaDriver;
import io.aeron.driver.ThreadingMode;
import io.aeron.logbuffer.BufferClaim;
import io.aeron.logbuffer.FragmentHandler;
import io.aeron.logbuffer.FrameDescriptor;
import org.agrona.concurrent.UnsafeBuffer;
import org.hft.examples.aeron.MarketDataCodec;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Locale;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

/** Standalone E2E lab. No order book and no JMH. Each worker owns its buffers and counters. */
public final class AeronIpcLab {
    public enum Mode { OFFER, CLAIM }
    public record Config(Mode mode, int count, int rate, int publisherCpu, int subscriberCpu,
                         boolean pauseSubscriber, long timeoutMillis) {
        public Config {
            if (mode == null || count <= 0 || rate < 0 || timeoutMillis <= 0
                    || publisherCpu < -1 || subscriberCpu < -1
                    || publisherCpu >= 64 || subscriberCpu >= 64
                    || (publisherCpu >= 0 && publisherCpu == subscriberCpu)) throw new IllegalArgumentException();
        }
    }
    public static final class Result {
        public final long[] negative = new long[5]; // NOT_CONNECTED..MAX_POSITION_EXCEEDED
        public final long[] latency;
        public long sent, received, fragments, firstSend, lastReceive;
        public long publisherCpuNs, subscriberCpuNs, publisherBytes, subscriberBytes;
        public long publisherWallNs, subscriberWallNs, pressurePosition, pressureLimit;
        public int maxPayloadLength;
        public boolean pauseReached;
        public long applicationMissing, applicationGapEvents, firstGapExpected, firstGapObserved;
        public int lossReportEntries;
        public long lossObservations, lossBytes;
        public Map<String, Long> driverBefore = Map.of(), driverAfter = Map.of();
        public final Map<String, Long> driverDelta = new LinkedHashMap<>();
        Result(int count) { latency = new long[count]; }
        public double seconds() { return (lastReceive - firstSend) / 1e9; }
        public long percentile(double p) { return latency[(int) Math.ceil(p * latency.length) - 1]; }
    }
    private static final com.sun.management.ThreadMXBean BEAN =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    private AeronIpcLab() { }

    public static Result run(Config c) throws Exception {
        return run(c, () -> { });
    }

    // Test seam: startup failure must stop the peer even before the traffic gate opens.
    static Result run(Config c, Runnable subscriberStartup) throws Exception {
        return run(c, subscriberStartup, false, 0);
    }

    public static Result runUdp(Config c, int skippedBusinessSequence) throws Exception {
        if (c.mode() != Mode.OFFER || c.pauseSubscriber() || skippedBusinessSequence < 0
                || skippedBusinessSequence == 1 || skippedBusinessSequence >= c.count())
            throw new IllegalArgumentException("UDP lab supports offer and an optional interior business gap");
        return run(c, () -> { }, true, skippedBusinessSequence);
    }

    private static Result run(Config c, Runnable subscriberStartup, boolean udp, int skip) throws Exception {
        if (!BEAN.isCurrentThreadCpuTimeSupported() || !BEAN.isThreadAllocatedMemorySupported())
            throw new IllegalStateException("Worker accounting unsupported");
        BEAN.setThreadCpuTimeEnabled(true);
        BEAN.setThreadAllocatedMemoryEnabled(true);
        int expectedMessages = c.count() - (skip > 0 ? 1 : 0);
        Result r = new Result(expectedMessages);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch ready = new CountDownLatch(2), go = new CountDownLatch(1);
        CountDownLatch paused = new CountDownLatch(1), pressured = new CountDownLatch(1);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(c.timeoutMillis());
        MediaDriver.Context context = new MediaDriver.Context().dirDeleteOnShutdown(true)
                .threadingMode(ThreadingMode.SHARED).ipcTermBufferLength(64 * 1024)
                .publicationTermBufferLength(64 * 1024)
                .errorHandler(e -> failure.compareAndSet(null, e));
        try (MediaDriver driver = MediaDriver.launchEmbedded(context);
             Aeron aeron = Aeron.connect(new Aeron.Context().aeronDirectoryName(driver.aeronDirectoryName())
                     .errorHandler(e -> failure.compareAndSet(null, e)));
             Subscription subscription = aeron.addSubscription(
                     udp ? "aeron:udp?endpoint=127.0.0.1:0|reliable=true" : "aeron:ipc", 161);
             Publication publication = aeron.addPublication(publicationChannel(subscription, udp, deadline, failure), 161)) {
            r.maxPayloadLength = publication.maxPayloadLength();
            if (MarketDataCodec.SIZE > r.maxPayloadLength) throw new IllegalStateException("Fragmentation possible");
            Thread subscriber = worker("AeronSubscriber", failure, () -> {
                WorkerAffinity.pin(c.subscriberCpu());
                subscriberStartup.run();
                BusinessSequenceValidator validator = udp ? new BusinessSequenceValidator(skip > 0) : null;
                FragmentHandler handler = (buffer, offset, length, header) -> {
                    long now = System.nanoTime(); // endpoint: complete message enters FragmentHandler
                    if ((header.flags() & FrameDescriptor.UNFRAGMENTED) != FrameDescriptor.UNFRAGMENTED)
                        throw new IllegalStateException("Unexpected fragment");
                    long timestamp = udp ? validator.validate(buffer, offset, length, now)
                            : MarketDataCodec.validate(buffer, offset, length, r.received + 1, now);
                    if (r.received >= expectedMessages) throw new IllegalStateException("Extra message");
                    r.latency[(int) r.received++] = now - timestamp;
                    r.lastReceive = now;
                };
                ready.countDown();
                await(go, deadline, failure);
                long wall = System.nanoTime(), cpu = BEAN.getCurrentThreadCpuTime();
                long bytes = BEAN.getThreadAllocatedBytes(Thread.currentThread().threadId());
                while (r.received < expectedMessages) {
                    check(deadline, failure);
                    if (c.pauseSubscriber() && !r.pauseReached && r.received >= 64) {
                        r.pauseReached = true;
                        paused.countDown();
                        await(pressured, deadline, failure); // resume only after REAL backpressure
                    }
                    int fragments = subscription.poll(handler, 32);
                    r.fragments += fragments;
                    if (fragments == 0) Thread.onSpinWait();
                }
                r.subscriberBytes = BEAN.getThreadAllocatedBytes(Thread.currentThread().threadId()) - bytes;
                r.subscriberCpuNs = BEAN.getCurrentThreadCpuTime() - cpu;
                r.subscriberWallNs = System.nanoTime() - wall;
                if (udp) {
                    r.applicationMissing = validator.missing;
                    r.applicationGapEvents = validator.gapEvents;
                    r.firstGapExpected = validator.firstExpected;
                    r.firstGapObserved = validator.firstObserved;
                }
            });
            Thread publisher = worker("AeronPublisher", failure, () -> {
                WorkerAffinity.pin(c.publisherCpu());
                UnsafeBuffer buffer = new UnsafeBuffer(ByteBuffer.allocateDirect(MarketDataCodec.SIZE));
                BufferClaim claim = new BufferClaim();
                while (!publication.isConnected()) { check(deadline, failure); Thread.onSpinWait(); }
                ready.countDown();
                await(go, deadline, failure);
                long wall = System.nanoTime(), cpu = BEAN.getCurrentThreadCpuTime();
                long bytes = BEAN.getThreadAllocatedBytes(Thread.currentThread().threadId());
                long schedule = System.nanoTime();
                for (long seq = 1; seq <= c.count(); seq++) {
                    if (seq == skip) continue; // no bytes for this business ID ever enter Aeron's log
                    if (c.rate() != 0) {
                        long target = schedule + (seq - 1) * 1_000_000_000L / c.rate();
                        long remaining;
                        while ((remaining = target - System.nanoTime()) > 0) {
                            check(deadline, failure);
                            if (remaining > 100_000) LockSupport.parkNanos(remaining - 50_000);
                            else Thread.onSpinWait();
                        }
                    }
                    long timestamp = System.nanoTime(); // frozen through ALL retries
                    if (seq == 1) r.firstSend = timestamp;
                    if (c.mode() == Mode.OFFER) MarketDataCodec.encode(buffer, 0, seq, timestamp);
                    while (true) {
                        check(deadline, failure);
                        long result = c.mode() == Mode.OFFER ? publication.offer(buffer, 0, MarketDataCodec.SIZE)
                                : publication.tryClaim(MarketDataCodec.SIZE, claim);
                        if (result > 0) {
                            if (c.mode() == Mode.CLAIM) {
                                try { MarketDataCodec.encode(claim.buffer(), claim.offset(), seq, timestamp); }
                                catch (Throwable e) { claim.abort(); throw e; }
                                claim.commit();
                            }
                            r.sent++;
                            break;
                        }
                        if (result > -1 || result < -5) throw new IllegalStateException("Unknown result " + result);
                        r.negative[(int) -result - 1]++;
                        if (result == Publication.CLOSED || result == Publication.MAX_POSITION_EXCEEDED)
                            throw new IllegalStateException("Terminal result " + result);
                        if (result == Publication.BACK_PRESSURED && paused.getCount() == 0 && pressured.getCount() != 0) {
                            r.pressurePosition = publication.position();
                            r.pressureLimit = publication.positionLimit();
                            pressured.countDown();
                        }
                        Thread.onSpinWait();
                    }
                }
                r.publisherBytes = BEAN.getThreadAllocatedBytes(Thread.currentThread().threadId()) - bytes;
                r.publisherCpuNs = BEAN.getCurrentThreadCpuTime() - cpu;
                r.publisherWallNs = System.nanoTime() - wall;
            });
            subscriber.start(); publisher.start();
            try {
                await(ready, deadline, failure);
                if (udp) r.driverBefore = DriverCounters.snapshot(driver.context());
                go.countDown();
                while (publisher.isAlive() || subscriber.isAlive()) {
                    check(deadline, failure);
                    publisher.join(10); subscriber.join(10);
                }
                check(deadline, failure);
                if (udp) DriverCounters.finish(driver, r);
            } finally {
                go.countDown();
                publisher.interrupt(); subscriber.interrupt();
                publisher.join(2_000); subscriber.join(2_000);
                if (publisher.isAlive() || subscriber.isAlive()) throw new IllegalStateException("Shutdown timeout");
            }
        }
        if (r.sent != expectedMessages || r.received != expectedMessages || r.fragments != expectedMessages)
            throw new IllegalStateException("Incomplete drain / fragmentation");
        if (udp && (r.applicationMissing != (skip > 0 ? 1 : 0)
                || r.applicationGapEvents != (skip > 0 ? 1 : 0)))
            throw new IllegalStateException("Unexpected application gaps");
        if (c.pauseSubscriber() && (!r.pauseReached || r.pressureLimit == 0
                || r.negative[1] == 0 || r.pressureLimit - r.pressurePosition >= 96))
            throw new IllegalStateException("Did not exhaust publication window while paused");
        Arrays.sort(r.latency); // outside measurement
        return r;
    }
    private static String publicationChannel(Subscription subscription, boolean udp, long deadline,
                                             AtomicReference<Throwable> failure) {
        if (!udp) return "aeron:ipc";
        String endpoint;
        while ((endpoint = subscription.resolvedEndpoint()) == null) {
            check(deadline, failure);
            LockSupport.parkNanos(100_000);
        }
        return "aeron:udp?endpoint=" + endpoint;
    }
    private static Thread worker(String name, AtomicReference<Throwable> failure, Runnable body) {
        Thread thread = new Thread(() -> { try { body.run(); } catch (Throwable e) { failure.compareAndSet(null, e); } }, name);
        thread.setDaemon(true); // deadline/interrupt/join still required; failure cannot keep the JVM alive
        return thread;
    }
    private static void check(long deadline, AtomicReference<Throwable> failure) {
        if (failure.get() != null) throw new IllegalStateException("Worker failed", failure.get());
        if (Thread.currentThread().isInterrupted() || System.nanoTime() - deadline >= 0)
            throw new IllegalStateException("Deadline or interruption");
    }
    private static void await(CountDownLatch latch, long deadline, AtomicReference<Throwable> failure) {
        while (latch.getCount() != 0) {
            check(deadline, failure);
            LockSupport.parkNanos(100_000);
        }
    }
    public static void main(String[] args) throws Exception {
        Mode mode = Mode.valueOf(args[0]);
        int rate = Integer.parseInt(args[1]), count = Integer.parseInt(args[2]);
        int pub = Integer.parseInt(args[3]), sub = Integer.parseInt(args[4]);
        for (int i = 0; i < 2; i++) run(new Config(mode, 200_000, 0, pub, sub, false, 30_000));
        Result r = run(new Config(mode, count, rate, pub, sub, false, 60_000));
        System.out.println("mode,rate,count,publisher_cpu,subscriber_cpu,received,fragments,max_payload,seconds,throughput_msg_s,p50_ns,p99_ns,p999_ns,max_ns,publisher_cpu_ns,subscriber_cpu_ns,publisher_cpu_pct,subscriber_cpu_pct,publisher_bytes,subscriber_bytes,publisher_B_s,subscriber_B_s,not_connected,back_pressured,admin_action,closed,max_position_exceeded");
        System.out.printf(Locale.ROOT, "%s,%d,%d,%d,%d,%d,%d,%d,%.9f,%.3f,%d,%d,%d,%d,%d,%d,%.3f,%.3f,%d,%d,%.3f,%.3f,%d,%d,%d,%d,%d%n",
                mode, rate, count, pub, sub, r.received, r.fragments, r.maxPayloadLength, r.seconds(), count / r.seconds(),
                r.percentile(.5), r.percentile(.99), r.percentile(.999), r.percentile(1), r.publisherCpuNs, r.subscriberCpuNs,
                100.0 * r.publisherCpuNs / r.publisherWallNs, 100.0 * r.subscriberCpuNs / r.subscriberWallNs,
                r.publisherBytes, r.subscriberBytes, r.publisherBytes / r.seconds(), r.subscriberBytes / r.seconds(),
                r.negative[0], r.negative[1], r.negative[2], r.negative[3], r.negative[4]);
    }
}
