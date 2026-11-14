package org.hft.experiments.netty;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.net.StandardProtocolFamily;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import org.hft.experiments.decoding.Event40;

/** Same sender and primitive callback for both transports; one mode/rate per fresh JVM. */
public final class UdpTransportComparison {
    private static final ThreadMXBean THREADS = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static final int BUFFER = 1 << 20;
    private static final long MAX_AGE = TimeUnit.SECONDS.toNanos(30);

    private UdpTransportComparison() { }

    static final class Samples implements PrimitiveConsumer {
        final long[] latency;
        int size;
        long last, checksum;
        Samples(int count) { latency = new long[count]; }
        @Override public void accept(long sequence, long timestamp, long id, long price, int quantity, byte side) {
            long now = System.nanoTime(); // E2E endpoint: entry into synchronous consumer, after validation.
            latency[size++] = now - timestamp;
            last = now;
            checksum += sequence + id + price + quantity + side;
        }
        long percentile(double q) { return size == 0 ? -1 : latency[(int) Math.ceil(size * q) - 1]; }
    }

    static long[] counters() {
        return new long[]{THREADS.getCurrentThreadCpuTime(),
                THREADS.getThreadAllocatedBytes(Thread.currentThread().threadId())};
    }

    // Same connected read()/Selector + drain-to-empty algorithm as LLT-014.2.
    static final class NioReceiver implements AutoCloseable {
        final DatagramChannel channel;
        final Selector selector;
        final Thread worker;
        volatile boolean stop;
        final CountDownLatch ready = new CountDownLatch(1);
        long[] before, after;

        NioReceiver(InetSocketAddress peer, DatagramDecoder decoder, AtomicReference<Throwable> failure)
                throws Exception {
            selector = Selector.open();
            channel = DatagramChannel.open(StandardProtocolFamily.INET);
            try {
                channel.setOption(StandardSocketOptions.SO_RCVBUF, BUFFER);
                channel.bind(new InetSocketAddress("127.0.0.1", 0));
                channel.connect(peer).configureBlocking(false);
                channel.register(selector, SelectionKey.OP_READ);
            } catch (Throwable ex) { channel.close(); selector.close(); throw ex; }
            worker = new Thread(() -> {
                ByteBuffer buffer = ByteBuffer.allocateDirect(41);
                before = counters();
                ready.countDown();
                try {
                    while (!stop) {
                        buffer.clear();
                        if (channel.read(buffer) > 0) {
                            buffer.flip();
                            decoder.decode(buffer);
                        } else {
                            if (stop) break;
                            selector.select();
                            selector.selectedKeys().clear();
                        }
                    }
                } catch (Throwable ex) { failure.compareAndSet(null, ex); }
                finally { after = counters(); }
            }, "NioSelectorReceiver");
            worker.start();
            if (!ready.await(5, TimeUnit.SECONDS)) { close(); throw new IllegalStateException("receiver not ready"); }
        }

        void finish() throws InterruptedException {
            stop = true;
            selector.wakeup();
            worker.join(5000);
            if (worker.isAlive()) throw new IllegalStateException("receiver timeout");
        }
        @Override public void close() throws Exception {
            try { finish(); } finally { channel.close(); selector.close(); }
        }
    }

    static void run(String mode, int rate, int count, boolean print) throws Exception {
        Samples samples = new Samples(count);
        DatagramDecoder decoder = new DatagramDecoder(count, MAX_AGE, System::nanoTime, samples);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        var os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        try (DatagramChannel sender = DatagramChannel.open(StandardProtocolFamily.INET)) {
            sender.setOption(StandardSocketOptions.SO_SNDBUF, BUFFER);
            sender.bind(new InetSocketAddress("127.0.0.1", 0));
            sender.configureBlocking(false);
            var peer = (InetSocketAddress) sender.getLocalAddress();
            NettyUdpReceiver netty = null;
            NioReceiver nio = null;
            try {
                InetSocketAddress target;
                int receiveBuffer;
                long[] before;
                if (mode.equals("NETTY")) {
                    netty = new NettyUdpReceiver(peer, BUFFER, decoder, failure);
                    target = (InetSocketAddress) netty.channel.localAddress();
                    receiveBuffer = netty.channel.config().getOption(io.netty.channel.ChannelOption.SO_RCVBUF);
                    before = netty.channel.eventLoop().submit(UdpTransportComparison::counters).get(5, TimeUnit.SECONDS);
                } else {
                    nio = new NioReceiver(peer, decoder, failure);
                    target = (InetSocketAddress) nio.channel.getLocalAddress();
                    receiveBuffer = nio.channel.getOption(StandardSocketOptions.SO_RCVBUF);
                    before = nio.before;
                }
                sender.connect(target);
                ByteBuffer tx = ByteBuffer.allocateDirect(Event40.SIZE);
                long sent = 0, zero = 0;
                long processBefore = os.getProcessCpuTime();
                long wallStart = System.nanoTime();
                long generatorBefore = THREADS.getCurrentThreadCpuTime();
                long start = System.nanoTime();
                for (int seq = 1; seq <= count; seq++) {
                    long remaining;
                    while ((remaining = (seq - 1L) * 1_000_000_000L / rate - (System.nanoTime() - start)) > 0) {
                        if (remaining > 100_000) LockSupport.parkNanos(remaining - 50_000);
                        else Thread.onSpinWait();
                        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    }
                    if (failure.get() != null) throw new IllegalStateException("receiver failed", failure.get());
                    if (System.nanoTime() - start > MAX_AGE) throw new IllegalStateException("sender deadline");
                    tx.clear();
                    Event40.encode(tx, 0, seq, System.nanoTime(), seq, 10_000L + seq, 10,
                            Event40.ADD, seq % 2 == 0 ? Event40.BUY : Event40.SELL, (short) 0);
                    int bytes = sender.write(tx);
                    if (bytes == Event40.SIZE) sent++;
                    else if (bytes == 0) zero++;
                    else throw new IllegalStateException("partial datagram");
                }
                long sendEnd = System.nanoTime();
                long generatorCpu = THREADS.getCurrentThreadCpuTime() - generatorBefore;
                long drainEnd = sendEnd + TimeUnit.MILLISECONDS.toNanos(300);
                long remaining;
                while ((remaining = drainEnd - System.nanoTime()) > 0) LockSupport.parkNanos(remaining);
                long[] after;
                if (netty != null) {
                    // One EventLoop task disables reads and publishes metrics before supervisor reads them.
                    NettyUdpReceiver receiver = netty;
                    after = receiver.channel.eventLoop().submit(() -> {
                        receiver.channel.config().setAutoRead(false);
                        return counters();
                    }).get(5, TimeUnit.SECONDS);
                } else {
                    nio.finish(); // join publishes receiver-owned counters and samples.
                    after = nio.after;
                }
                long wall = System.nanoTime() - wallStart;
                long process = os.getProcessCpuTime() - processBefore;
                if (failure.get() != null) throw new IllegalStateException("receiver failed", failure.get());
                Arrays.sort(samples.latency, 0, samples.size);
                if (print) {
                    System.out.println("mode,rate,count,sent,received,missing,invalid,duplicates,out_of_order,zero_sends,send_msg_s,receive_msg_s,p50_ns,p99_ns,p999_ns,max_ns,receiver_cpu_ns,generator_cpu_ns,process_cpu_ns,wall_ns,process_cpu_percent,receiver_alloc_bytes,alloc_bytes_per_received,rcvbuf,sndbuf,checksum");
                    System.out.printf(Locale.ROOT,
                            "%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%.3f,%.3f,%d,%d,%d,%d,%d,%d,%d,%d,%.3f,%d,%.3f,%d,%d,%d%n",
                            mode, rate, count, sent, decoder.received, decoder.missing(), decoder.invalid,
                            decoder.duplicates, decoder.outOfOrder, zero, sent * 1e9 / (sendEnd - start),
                            samples.size == 0 ? 0 : samples.size * 1e9 / (samples.last - start),
                            samples.percentile(.5), samples.percentile(.99), samples.percentile(.999), samples.percentile(1),
                            after[0] - before[0], generatorCpu, process, wall, process * 100.0 / wall,
                            after[1] - before[1], decoder.received == 0 ? 0 : (after[1] - before[1]) / (double) decoder.received,
                            receiveBuffer, sender.getOption(StandardSocketOptions.SO_SNDBUF), samples.checksum);
                }
            } finally {
                if (netty != null) netty.close();
                if (nio != null) nio.close();
            }
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 3 || !(args[0].equals("NIO") || args[0].equals("NETTY")))
            throw new IllegalArgumentException("NIO|NETTY <10000|100000> <count <=1000000>");
        int rate = Integer.parseInt(args[1]), count = Integer.parseInt(args[2]);
        if ((rate != 10_000 && rate != 100_000) || count <= 0 || count > 1_000_000)
            throw new IllegalArgumentException("invalid rate/count");
        THREADS.setThreadCpuTimeEnabled(true);
        if (!THREADS.isThreadAllocatedMemorySupported()) throw new IllegalStateException("allocation counters unavailable");
        THREADS.setThreadAllocatedMemoryEnabled(true);
        for (int i = 0; i < 2; i++) run(args[0], rate, rate, false);
        run(args[0], rate, count, true);
    }
}
