package org.hft.experiments.udp;

import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.net.StandardProtocolFamily;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.DatagramChannel;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

/**
 * Two platform workers, one JVM clock; standalone UDP loopback experiment.
 */
public final class UdpMarketDataLab {
    static final int SIZE = 24;

    private UdpMarketDataLab() {
    }

    static void encode(ByteBuffer b, long sequence, long timestamp, int price, int quantity) {
        if (sequence <= 0 || price <= 0 || quantity <= 0) throw new IllegalArgumentException();
        b.clear().order(ByteOrder.BIG_ENDIAN);
        b.putLong(sequence).putLong(timestamp).putInt(price).putInt(quantity).flip();
    }

    // Absolute reads: caller supplies a flipped datagram; validation has no state mutation.
    static boolean valid(ByteBuffer b, int count, long now, int limit) {
        if (b.remaining() != SIZE) return false;
        int p = b.position();
        long seq = b.getLong(p);
        return seq > 0 && seq <= count && b.getInt(p + 16) > 0
                && b.getInt(p + 20) > 0 && now - b.getLong(p + 8) >= 0
                && now - b.getLong(p + 8) <= TimeUnit.SECONDS.toNanos(limit);
    }

    static final class MetricsCollector {
        final boolean[] seen;
        final long[] latency;
        int received, unique, duplicates, outOfOrder, invalid, gaps, gapEvents, high;
        long lastReceive;

        MetricsCollector(int count) {
            seen = new boolean[count + 1];
            latency = new long[count];
        }

        void record(int seq, long delay, long now) {
            received++;
            if (seen[seq]) {
                duplicates++;
                return;
            }
            if (seq < high) outOfOrder++;
            if (seq > high + 1) {
                gapEvents++;
                gaps += seq - high - 1;
            }
            high = Math.max(high, seq);
            seen[seq] = true;
            latency[unique++] = delay;
            lastReceive = now;
        }

        long percentile(double q) {
            return unique == 0 ? -1 : latency[(int) Math.ceil(q * unique) - 1];
        }
    }

    static final class Control {
        volatile boolean done;
        volatile long doneAt;
        long start, sendEnd, sent, attempted, zeroSends, generatorCpu, receiverCpu;
    }

    record Result(MetricsCollector metrics, Control control, long wallNs, long processCpuNs,
                  int receiveBuffer, int sendBuffer) {
    }

    interface RunObserver {
        void beforeTraffic(int receiverPort, int receiveBuffer, int sendBuffer) throws Exception;
        void afterTraffic() throws Exception;
    }

    static Result run(int count, int rate, int skip, int drainMs) throws Exception {
        return run(count, rate, skip, drainMs, 1 << 20, null);
    }

    static Result run(int count, int rate, int skip, int drainMs, int requestedReceiveBuffer,
                      RunObserver observer) throws Exception {
        if (count <= 0 || count > 1_000_000 || rate < 0 || skip < 0 || skip > count || drainMs <= 0
                || requestedReceiveBuffer <= 0)
            throw new IllegalArgumentException("invalid run configuration");
        int limit = 15 + (rate == 0 ? 0 : (int) Math.ceil(count / (double) rate));
        MetricsCollector metrics = new MetricsCollector(count);
        Control control = new Control();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch ready = new CountDownLatch(1);
        CountDownLatch parked = new CountDownLatch(2);
        CountDownLatch launch = new CountDownLatch(observer == null ? 0 : 1);
        var threads = ManagementFactory.getThreadMXBean();
        if (!threads.isCurrentThreadCpuTimeSupported()) throw new IllegalStateException("CPU clock unavailable");
        threads.setThreadCpuTimeEnabled(true);
        var os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        try (DatagramChannel receiver = DatagramChannel.open(StandardProtocolFamily.INET);
             DatagramChannel sender = DatagramChannel.open(StandardProtocolFamily.INET)) {
            receiver.setOption(StandardSocketOptions.SO_RCVBUF, requestedReceiveBuffer);
            sender.setOption(StandardSocketOptions.SO_SNDBUF, 1 << 20);
            receiver.bind(new InetSocketAddress("127.0.0.1", 0));
            sender.bind(new InetSocketAddress("127.0.0.1", 0));
            receiver.connect(sender.getLocalAddress());
            sender.connect(receiver.getLocalAddress());
            receiver.configureBlocking(false);
            sender.configureBlocking(false);
            var target = receiver.getLocalAddress();
            // Extra byte detects oversized datagrams, including truncated larger packets.
            ByteBuffer rx = ByteBuffer.allocateDirect(SIZE + 1).order(ByteOrder.BIG_ENDIAN);
            ByteBuffer tx = ByteBuffer.allocateDirect(SIZE);
            Thread feedReceiver = new Thread(() -> {
                if (!awaitLaunch(parked, launch, failure)) return;
                long cpu = threads.getCurrentThreadCpuTime();
                long begin = System.nanoTime();
                ready.countDown();
                try {
                    while (!Thread.currentThread().isInterrupted()) {
                        rx.clear();
                        var source = receiver.receive(rx);
                        long now = System.nanoTime(); // first timestamp after receive returns
                        if (source != null) {
                            rx.flip();
                            if (!valid(rx, count, now, limit)) metrics.invalid++;
                            else metrics.record((int) rx.getLong(0), now - rx.getLong(8), now);
                        } else Thread.onSpinWait();
                        if (now - begin >= TimeUnit.SECONDS.toNanos(limit))
                            throw new IllegalStateException("receiver hard deadline exceeded");
                        if (control.done && now - control.doneAt >= TimeUnit.MILLISECONDS.toNanos(drainMs)) break;
                    }
                } catch (Throwable ex) {
                    failure.compareAndSet(null, ex);
                } finally {
                    control.receiverCpu = threads.getCurrentThreadCpuTime() - cpu;
                }
            }, "FeedReceiver");
            Thread feedGenerator = new Thread(() -> {
                if (!awaitLaunch(parked, launch, failure)) return;
                long cpu = threads.getCurrentThreadCpuTime();
                try {
                    if (!ready.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("receiver not ready");
                    control.start = System.nanoTime();
                    for (int seq = 1; seq <= count; seq++) {
                        if (failure.get() != null || Thread.currentThread().isInterrupted())
                            throw new IllegalStateException("receiver failed or interrupted");
                        if (rate != 0) {
                            long offset = (seq - 1L) * 1_000_000_000L / rate;
                            long remaining;
                            while ((remaining = offset - (System.nanoTime() - control.start)) > 0) {
                                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                                if (remaining > 100_000) LockSupport.parkNanos(remaining - 50_000);
                                else Thread.onSpinWait();
                            }
                        }
                        if (System.nanoTime() - control.start > TimeUnit.SECONDS.toNanos(limit))
                            throw new IllegalStateException("sender deadline exceeded");
                        if (seq == skip) continue;
                        control.attempted++;
                        encode(tx, seq, System.nanoTime(), 10_000, 10);
                        int bytes = sender.send(tx, target);
                        if (bytes == SIZE) control.sent++;
                        else if (bytes == 0) control.zeroSends++;
                        else throw new IllegalStateException("partial datagram");
                    }
                } catch (Throwable ex) {
                    failure.compareAndSet(null, ex);
                } finally {
                    control.sendEnd = System.nanoTime();
                    control.generatorCpu = threads.getCurrentThreadCpuTime() - cpu;
                    control.doneAt = System.nanoTime();
                    control.done = true;
                }
            }, "FeedGenerator");
            long wall = System.nanoTime(), cpu = os.getProcessCpuTime();
            feedReceiver.start();
            feedGenerator.start();
            try {
                if (observer != null) {
                    if (!parked.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("workers not parked");
                    observer.beforeTraffic(((InetSocketAddress) receiver.getLocalAddress()).getPort(),
                            receiver.getOption(StandardSocketOptions.SO_RCVBUF),
                            sender.getOption(StandardSocketOptions.SO_SNDBUF));
                    wall = System.nanoTime();
                    cpu = os.getProcessCpuTime();
                    launch.countDown();
                }
                feedGenerator.join(TimeUnit.SECONDS.toMillis(limit + 2));
                feedReceiver.join(TimeUnit.SECONDS.toMillis(limit + 2));
                if (feedGenerator.isAlive() || feedReceiver.isAlive())
                    throw new IllegalStateException("worker timeout");
            } finally {
                feedGenerator.interrupt();
                feedReceiver.interrupt();
                feedGenerator.join(2000);
                feedReceiver.join(2000);
            }
            if (failure.get() != null) throw new IllegalStateException("UDP run failed", failure.get());
            long elapsed = System.nanoTime() - wall, processCpu = os.getProcessCpuTime() - cpu;
            if (observer != null) observer.afterTraffic(); // socket remains open for final drop/queue snapshot
            Arrays.sort(metrics.latency, 0, metrics.unique);
            return new Result(metrics, control, elapsed, processCpu,
                    receiver.getOption(StandardSocketOptions.SO_RCVBUF), sender.getOption(StandardSocketOptions.SO_SNDBUF));
        }
    }

    private static boolean awaitLaunch(CountDownLatch parked, CountDownLatch launch,
                                       AtomicReference<Throwable> failure) {
        parked.countDown();
        try {
            launch.await();
            return true;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            failure.compareAndSet(null, ex);
            return false;
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2 || !Arrays.asList("A", "B", "C", "gap", "tail").contains(args[0]))
            throw new IllegalArgumentException("Usage: A|B|C|gap|tail <count 50001..1000000>");
        int count = Integer.parseInt(args[1]);
        if (count < 50_001 || count > 1_000_000) throw new IllegalArgumentException("count out of range");
        int rate = switch (args[0]) {
            case "A", "gap", "tail" -> 10_000;
            case "B" -> 100_000;
            default -> 0;
        };
        for (int i = 0; i < 2; i++) run(rate == 0 ? 100_000 : 20_000, rate, 0, 100);
        int skip = args[0].equals("gap") ? 50_000 : args[0].equals("tail") ? count : 0;
        Result r = run(count, rate, skip, 300);
        printResult(args[0], count, r);
    }

    static void printResult(String scenario, int count, Result r) {
        MetricsCollector m = r.metrics();
        Control c = r.control();
        double sendRate = c.sent * 1e9 / (c.sendEnd - c.start);
        double receiveRate = m.unique == 0 ? 0 : m.unique * 1e9 / (m.lastReceive - c.start);
        System.out.println("scenario,count,attempted,sent,received,unique,gaps,gap_events,duplicates,out_of_order,missing,invalid,zero_sends,send_msg_s,receive_msg_s,p50_ns,p90_ns,p99_ns,p999_ns,max_ns,process_cpu_percent,generator_cpu_ns,receiver_cpu_ns,wall_ns,rcvbuf,sndbuf");
        System.out.printf(Locale.ROOT, "%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%.3f,%.3f,%d,%d,%d,%d,%d,%.3f,%d,%d,%d,%d,%d%n",
                scenario, count, c.attempted, c.sent, m.received, m.unique, m.gaps, m.gapEvents,
                m.duplicates, m.outOfOrder, count - m.unique, m.invalid, c.zeroSends, sendRate, receiveRate,
                m.percentile(.5), m.percentile(.9), m.percentile(.99), m.percentile(.999), m.percentile(1),
                100.0 * r.processCpuNs() / r.wallNs(), c.generatorCpu, c.receiverCpu, r.wallNs(), r.receiveBuffer(), r.sendBuffer());
    }
}
