package org.hft.experiments.aeron;

import io.aeron.*;
import io.aeron.driver.MediaDriver;
import io.aeron.logbuffer.FragmentHandler;
import io.aeron.logbuffer.FrameDescriptor;
import org.agrona.concurrent.UnsafeBuffer;
import org.hft.concurrent.SpscRingBuffer;
import org.hft.experiments.pipeline.*;
import org.hft.experiments.orderbook.OrderBook;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Measurement-only orchestration. The readable correctness pipeline remains uninstrumented. */
public final class BookPipelineBenchmark {
    public enum Instrumentation { E2E, SEGMENTS }
    public record Config(AeronBookPipeline.Transport transport, AeronBookPipeline.Mode mode,
                         Instrumentation instrumentation, int count, int rate, int capacity,
                         int senderCpu, int receiverCpu, int bookCpu, long timeoutMillis) {
        public Config {
            Objects.requireNonNull(transport); Objects.requireNonNull(mode); Objects.requireNonNull(instrumentation);
            if (count <= 0 || count % 8 != 0 || rate < 0 || rate > 1_000_000_000 || timeoutMillis <= 0
                    || timeoutMillis > 300_000 || capacity <= 0 || (capacity & (capacity - 1)) != 0
                    || senderCpu < -1 || receiverCpu < -1 || bookCpu < -1
                    || senderCpu >= 64 || receiverCpu >= 64 || bookCpu >= 64)
                throw new IllegalArgumentException("Invalid benchmark configuration");
            if ((senderCpu >= 0 && senderCpu == receiverCpu) || (mode == AeronBookPipeline.Mode.SPSC
                    && bookCpu >= 0 && (bookCpu == senderCpu || bookCpu == receiverCpu)))
                throw new IllegalArgumentException("Workers must use distinct logical CPUs");
        }
        boolean segments() { return instrumentation == Instrumentation.SEGMENTS; }
    }

    private static final VarHandle LONGS = MethodHandles.arrayElementVarHandle(long[].class);
    private static final com.sun.management.ThreadMXBean BEAN =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static final com.sun.management.OperatingSystemMXBean OS =
            (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
    private BookPipelineBenchmark() { }

    public static final class Result {
        public final Config config;
        public final Map<String, long[]> samples = new LinkedHashMap<>();
        final long[] sentAt;
        final long[] cpuNs = new long[3], allocatedBytes = new long[3], wallNs = new long[3];
        final OrderBook book = new OrderBook();
        long expected = 1, applied, received, sent, firstSend, lastApply, scheduleStart;
        long publicationBackpressure, notConnected, adminAction, failedOffers, processCpuNs, gcCount, gcMillis;
        String rejection;
        BookReconstructor.Result bookResult;
        Result(Config config) {
            this.config = config;
            sentAt = new long[config.count()];
            samples.put("e2e", new long[config.count()]);
            samples.put("scheduled_e2e", new long[config.count()]);
            if (config.segments()) {
                for (String name : List.of("transport", "decode_adapter", "validation", "book", "receiver_dispatch"))
                    samples.put(name, new long[config.count()]);
                if (config.mode() == AeronBookPipeline.Mode.SPSC)
                    for (String name : List.of("handoff_wait", "queue_hop")) samples.put(name, new long[config.count()]);
            }
        }
        public BookReconstructor.Result bookResult() { return bookResult; }
        public long applied() { return applied; }
        public long received() { return received; }
        public double throughput() { return applied * 1e9 / (lastApply - firstSend); }
        void sample(String segment, int index, long value) {
            if (value < 0) throw new IllegalStateException("Negative " + segment + " interval");
            samples.get(segment)[index] = value;
        }
    }

    public static Result run(Config config) throws Exception {
        var events = DeterministicFeed.events(config.count() / 8);
        var encoder = new L3Codec();
        var frames = new ArrayList<byte[]>(events.size());
        var reference = new OrderBook();
        for (var event : events) {
            byte[] frame = new byte[L3Codec.FRAME_BYTES];
            encoder.encode(new UnsafeBuffer(frame), 0, event);
            frames.add(frame);
            reference.apply(event.change());
        }
        Result result = runFrames(config, frames, () -> { });
        if (result.rejection != null || result.applied != config.count() || result.received != config.count()
                || !reference.snapshot(Integer.MAX_VALUE).equals(result.bookResult.snapshot())
                || !reference.checksum().equals(result.bookResult.checksum()))
            throw new IllegalStateException("Measured replay failed correctness verification: " + result.rejection);
        return result;
    }

    // Fault/startup seam for tests; production measurements use run() and require full correctness.
    static Result runFrames(Config c, List<byte[]> frames, Runnable receiverStartup) throws Exception {
        if (frames.size() != c.count()) throw new IllegalArgumentException("Frame count");
        if (!BEAN.isCurrentThreadCpuTimeSupported() || !BEAN.isThreadAllocatedMemorySupported())
            throw new IllegalStateException("Worker accounting unsupported");
        BEAN.setThreadCpuTimeEnabled(true); BEAN.setThreadAllocatedMemoryEnabled(true);
        Result r = new Result(c);
        var failure = new AtomicReference<Throwable>();
        var receiverDone = new AtomicBoolean();
        int workerCount = c.mode() == AeronBookPipeline.Mode.SPSC ? 3 : 2;
        var ready = new CountDownLatch(workerCount);
        var go = new CountDownLatch(1);
        var handoff = new Handoff(c.capacity());
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(c.timeoutMillis());
        try (var driver = MediaDriver.launchEmbedded(new MediaDriver.Context().dirDeleteOnShutdown(true)
                     .errorHandler(error -> failure.compareAndSet(null, error)));
             var aeron = Aeron.connect(new Aeron.Context().aeronDirectoryName(driver.aeronDirectoryName())
                     .errorHandler(error -> failure.compareAndSet(null, error)));
             var subscription = aeron.addSubscription(c.transport() == AeronBookPipeline.Transport.IPC
                     ? "aeron:ipc" : "aeron:udp?endpoint=127.0.0.1:0|reliable=true", 182)) {
            String channel;
            do {
                check(deadline, failure);
                channel = c.transport() == AeronBookPipeline.Transport.IPC
                        ? "aeron:ipc" : subscription.tryResolveChannelEndpointPort();
                if (channel == null) Thread.onSpinWait();
            } while (channel == null);
            try (var publication = aeron.addPublication(channel, 182)) {
                for (byte[] frame : frames)
                    if (frame.length == 0 || frame.length > publication.maxPayloadLength())
                        throw new IllegalArgumentException("Requires nonempty unfragmented frames");
                Thread receiver = worker("BookMetricsReceiver", failure, () -> {
                    WorkerAffinity.pin(c.receiverCpu());
                    receiverStartup.run();
                    var codec = new L3Codec();
                    FragmentHandler handler = (buffer, offset, length, header) -> {
                        long t1 = c.segments() ? System.nanoTime() : 0;
                        if ((header.flags() & FrameDescriptor.UNFRAGMENTED) != FrameDescriptor.UNFRAGMENTED)
                            throw new IllegalStateException("Unexpected fragment");
                        L3Codec.Event event = null;
                        String rejection = null;
                        try { event = codec.decode(buffer, offset, length); }
                        catch (RuntimeException error) { rejection = error.toString(); }
                        long t2 = c.segments() ? System.nanoTime() : 0;
                        if (c.mode() == AeronBookPipeline.Mode.SINGLE_THREAD) apply(r, event, rejection, t1, t2, t2);
                        else {
                            var delivery = new Handoff.Delivery(event, rejection);
                            // Slot timestamps are captured immediately before the ready publication.
                            while (!handoff.offer(delivery, t1, t2, c.segments())) {
                                r.failedOffers++;
                                check(deadline, failure); Thread.onSpinWait();
                            }
                        }
                        r.received++;
                    };
                    ready.countDown(); await(go, deadline, failure);
                    long[] before = accountStart();
                    while (r.received < c.count()) {
                        check(deadline, failure);
                        if (subscription.poll(handler, 32) == 0) Thread.onSpinWait();
                    }
                    accountEnd(r, 1, before);
                    receiverDone.set(true);
                });
                Thread consumer = workerCount == 3 ? worker("BookMetricsBook", failure, () -> {
                    WorkerAffinity.pin(c.bookCpu());
                    ready.countDown(); await(go, deadline, failure);
                    long[] before = accountStart();
                    while (true) {
                        check(deadline, failure);
                        if (handoff.poll(r)) continue;
                        if (receiverDone.get() && !handoff.poll(r)) break;
                        Thread.onSpinWait();
                    }
                    accountEnd(r, 2, before);
                }) : null;
                Thread sender = worker("BookMetricsSender", failure, () -> {
                    WorkerAffinity.pin(c.senderCpu());
                    var buffer = new UnsafeBuffer();
                    while (!publication.isConnected()) { check(deadline, failure); Thread.onSpinWait(); }
                    ready.countDown(); await(go, deadline, failure);
                    long[] before = accountStart();
                    r.scheduleStart = System.nanoTime();
                    for (int index = 0; index < c.count(); index++) {
                        long target = c.rate() == 0 ? 0 : r.scheduleStart + index * 1_000_000_000L / c.rate();
                        if (c.rate() != 0) while (System.nanoTime() - target < 0) {
                            check(deadline, failure); Thread.onSpinWait();
                        }
                        buffer.wrap(frames.get(index)); // ready SBE frame, no encoding in transport interval
                        long t0 = System.nanoTime(); // frozen before first offer, including all retry time
                        LONGS.setRelease(r.sentAt, index, t0);
                        if (index == 0) r.firstSend = t0;
                        while (true) {
                            check(deadline, failure);
                            long status = publication.offer(buffer, 0, frames.get(index).length);
                            if (status > 0) { r.sent++; break; }
                            if (status == Publication.BACK_PRESSURED) r.publicationBackpressure++;
                            else if (status == Publication.ADMIN_ACTION) r.adminAction++;
                            else if (status == Publication.NOT_CONNECTED) r.notConnected++;
                            else throw new IllegalStateException("Terminal publication status " + status);
                            Thread.onSpinWait();
                        }
                    }
                    accountEnd(r, 0, before);
                });
                Thread[] workers = consumer == null ? new Thread[]{sender, receiver} : new Thread[]{sender, receiver, consumer};
                for (Thread thread : workers) thread.start();
                try {
                    await(ready, deadline, failure);
                    long processStart = OS.getProcessCpuTime(), gcCount = gc(false), gcTime = gc(true);
                    go.countDown();
                    while (Arrays.stream(workers).anyMatch(Thread::isAlive)) {
                        check(deadline, failure);
                        for (Thread thread : workers) thread.join(5);
                    }
                    check(deadline, failure);
                    r.processCpuNs = OS.getProcessCpuTime() - processStart;
                    r.gcCount = gc(false) - gcCount; r.gcMillis = gc(true) - gcTime;
                } finally {
                    go.countDown();
                    stop(workers);
                }
            }
        }
        r.bookResult = new BookReconstructor.Result(r.rejection == null ? BookReconstructor.State.SYNCED
                : BookReconstructor.State.DESYNCED, r.expected, r.rejection,
                r.book.snapshot(Integer.MAX_VALUE), r.book.checksum());
        return r;
    }

    /** Only sequencing is instrumented here; all domain validation/mutation remains in OrderBook.apply. */
    private static void apply(Result r, L3Codec.Event event, String wireError, long t1, long t2, long dispatch) {
        if (r.rejection != null) return;
        if (wireError != null) { r.rejection = wireError; return; }
        long validationStart = r.config.segments() ? System.nanoTime() : 0;
        if (event.sequence() != r.expected || r.expected == Long.MAX_VALUE) {
            r.rejection = "Expected " + r.expected + ", received " + event.sequence(); return;
        }
        long t3 = r.config.segments() ? System.nanoTime() : 0;
        try { r.book.apply(event.change()); }
        catch (RuntimeException error) { r.rejection = error.toString(); return; }
        long t4 = System.nanoTime();
        int index = (int) (r.expected - 1);
        r.expected++; r.applied++; r.lastApply = t4;
        long t0 = (long) LONGS.getAcquire(r.sentAt, index);
        r.sample("e2e", index, t4 - t0);
        r.sample("scheduled_e2e", index, r.config.rate() == 0 ? t4 - t0
                : t4 - (r.scheduleStart + index * 1_000_000_000L / r.config.rate()));
        if (r.config.segments()) {
            r.sample("transport", index, t1 - t0);
            r.sample("decode_adapter", index, t2 - t1);
            r.sample("receiver_dispatch", index, validationStart - dispatch);
            r.sample("validation", index, t3 - validationStart);
            r.sample("book", index, t4 - t3);
        }
    }

    private static final class Handoff {
        record Delivery(L3Codec.Event event, String error) { }
        final SpscRingBuffer ready, free;
        final Delivery[] deliveries;
        final long[] receivedAt, decodedAt, publishedAt;
        final SpscRingBuffer.Message producerTarget = new SpscRingBuffer.Message();
        final SpscRingBuffer.Message consumerTarget = new SpscRingBuffer.Message();
        Handoff(int capacity) {
            ready = new SpscRingBuffer(capacity); free = new SpscRingBuffer(capacity);
            deliveries = new Delivery[capacity];
            receivedAt = new long[capacity]; decodedAt = new long[capacity]; publishedAt = new long[capacity];
            for (int slot = 0; slot < capacity; slot++) free.offer(slot, 0);
        }
        boolean offer(Delivery delivery, long t1, long t2, boolean segments) {
            if (!free.poll(producerTarget)) return false;
            int slot = (int) producerTarget.bid();
            deliveries[slot] = delivery; receivedAt[slot] = t1; decodedAt[slot] = t2;
            publishedAt[slot] = segments ? System.nanoTime() : 0;
            if (!ready.offer(slot, 0)) throw new IllegalStateException("Broken ready/free ownership");
            return true;
        }
        boolean poll(Result r) {
            if (!ready.poll(consumerTarget)) return false;
            long consumedAt = r.config.segments() ? System.nanoTime() : 0;
            int slot = (int) consumerTarget.bid();
            long before = r.applied;
            Delivery delivery = deliveries[slot];
            apply(r, delivery.event(), delivery.error(), receivedAt[slot], decodedAt[slot], consumedAt);
            if (r.config.segments() && r.applied != before) {
                int index = (int) (r.applied - 1);
                r.sample("handoff_wait", index, publishedAt[slot] - decodedAt[slot]);
                r.sample("queue_hop", index, consumedAt - publishedAt[slot]);
            }
            deliveries[slot] = null;
            if (!free.offer(slot, 0)) throw new IllegalStateException("Broken free/ready ownership");
            return true;
        }
    }

    private static long[] accountStart() {
        return new long[]{System.nanoTime(), BEAN.getCurrentThreadCpuTime(),
                BEAN.getThreadAllocatedBytes(Thread.currentThread().threadId())};
    }
    private static void accountEnd(Result r, int index, long[] before) {
        r.allocatedBytes[index] = BEAN.getThreadAllocatedBytes(Thread.currentThread().threadId()) - before[2];
        r.cpuNs[index] = BEAN.getCurrentThreadCpuTime() - before[1];
        r.wallNs[index] = System.nanoTime() - before[0];
    }
    private static long gc(boolean time) {
        return ManagementFactory.getGarbageCollectorMXBeans().stream()
                .mapToLong(bean -> Math.max(0, time ? bean.getCollectionTime() : bean.getCollectionCount())).sum();
    }
    private static Thread worker(String name, AtomicReference<Throwable> failure, Runnable action) {
        Thread thread = new Thread(() -> { try { action.run(); } catch (Throwable error) { failure.compareAndSet(null, error); } }, name);
        thread.setDaemon(true); return thread;
    }
    private static void await(CountDownLatch latch, long deadline, AtomicReference<Throwable> failure) {
        while (latch.getCount() != 0) {
            check(deadline, failure);
            try { latch.await(5, TimeUnit.MILLISECONDS); }
            catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IllegalStateException(error); }
        }
    }
    private static void check(long deadline, AtomicReference<Throwable> failure) {
        if (failure.get() != null) throw new IllegalStateException("Measurement worker failed", failure.get());
        if (Thread.currentThread().isInterrupted() || System.nanoTime() - deadline >= 0)
            throw new IllegalStateException("Measurement deadline/interruption");
    }
    private static void stop(Thread[] workers) {
        boolean interrupted = Thread.interrupted();
        long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        for (Thread thread : workers) thread.interrupt();
        try {
            for (Thread thread : workers) {
                while (thread.isAlive() && System.nanoTime() - deadline < 0) {
                    try { thread.join(5); } catch (InterruptedException error) { interrupted = true; }
                }
                if (thread.isAlive()) throw new IllegalStateException("Worker shutdown timeout");
            }
        } finally { if (interrupted) Thread.currentThread().interrupt(); }
    }

    static long percentile(long[] sorted, double p) {
        if (sorted.length == 0 || p <= 0 || p > 1) throw new IllegalArgumentException();
        return sorted[(int) Math.ceil(p * sorted.length) - 1];
    }
    private static void print(Result r) {
        System.out.println("transport,mode,instrumentation,rate,count,segment,samples,p50_ns,p99_ns,p999_ns,max_ns,throughput_msg_s,"
                + "sent,received,applied,missing_frames,unapplied,publication_backpressure,admin_action,not_connected,failed_offers,"
                + "sender_cpu_ns,receiver_cpu_ns,book_cpu_ns,sender_wall_ns,receiver_wall_ns,book_wall_ns,"
                + "sender_bytes,receiver_bytes,book_bytes,process_cpu_ns,gc_count,gc_ms,checksum");
        for (var entry : r.samples.entrySet()) {
            long[] sorted = Arrays.copyOf(entry.getValue(), (int) r.applied);
            Arrays.sort(sorted);
            System.out.printf(Locale.ROOT, "%s,%s,%s,%d,%d,%s,%d,%d,%d,%d,%d,%.3f,%d,%d,%d,%d,%d,%d,%d,%d,%d,"
                            + "%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%s%n",
                    r.config.transport(), r.config.mode(), r.config.instrumentation(), r.config.rate(), r.config.count(),
                    entry.getKey(), sorted.length, percentile(sorted, .5), percentile(sorted, .99), percentile(sorted, .999),
                    sorted[sorted.length - 1], r.throughput(), r.sent, r.received, r.applied, r.config.count() - r.received,
                    r.config.count() - r.applied, r.publicationBackpressure, r.adminAction, r.notConnected, r.failedOffers,
                    r.cpuNs[0], r.cpuNs[1], r.cpuNs[2], r.wallNs[0], r.wallNs[1], r.wallNs[2],
                    r.allocatedBytes[0], r.allocatedBytes[1], r.allocatedBytes[2], r.processCpuNs, r.gcCount, r.gcMillis,
                    r.bookResult.checksum());
        }
    }
    public static void main(String[] args) throws Exception {
        if (args.length != 9) throw new IllegalArgumentException("transport mode instrumentation rate count senderCpu receiverCpu bookCpu warmups");
        var c = new Config(AeronBookPipeline.Transport.valueOf(args[0]), AeronBookPipeline.Mode.valueOf(args[1]),
                Instrumentation.valueOf(args[2]), Integer.parseInt(args[4]), Integer.parseInt(args[3]), 1024,
                Integer.parseInt(args[5]), Integer.parseInt(args[6]), Integer.parseInt(args[7]), 30_000);
        int warmups = Integer.parseInt(args[8]);
        if (warmups < 0 || warmups > 10) throw new IllegalArgumentException("warmups");
        for (int i = 0; i < warmups; i++) run(new Config(c.transport(), c.mode(), c.instrumentation(),
                c.count(), 0, c.capacity(), c.senderCpu(), c.receiverCpu(), c.bookCpu(), c.timeoutMillis()));
        print(run(c));
    }
}
