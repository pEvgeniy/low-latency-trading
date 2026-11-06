package org.hft.experiments.tcp;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.net.StandardProtocolFamily;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.channels.WritableByteChannel;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

/**
 * Blocking TCP, two platform workers in one JVM, one nanoTime clock.
 */
public final class TcpMarketDataLab {
    private TcpMarketDataLab() {
    }

    static void encode(ByteBuffer buffer, long sequence, long timestamp, int price, int quantity) {
        if (sequence <= 0 || price <= 0 || quantity <= 0) throw new IllegalArgumentException();
        buffer.clear().order(ByteOrder.BIG_ENDIAN);
        buffer.putInt(24).putLong(sequence).putLong(timestamp).putInt(price).putInt(quantity).flip();
    }

    /**
     * Blocking channel contract; retries partial/zero writes without rewinding.
     */
    static void writeFully(WritableByteChannel channel, ByteBuffer frame) throws IOException {
        while (frame.hasRemaining()) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("write interrupted");
            int written = channel.write(frame);
            if (written < 0) throw new IOException("negative write");
            if (written == 0) Thread.onSpinWait();
        }
    }

    static final class Metrics implements StreamingFrameDecoder.Handler {
        final long[] latency;
        int received;
        long lastReceive;
        final long limitNs;

        Metrics(int count, long limitNs) {
            latency = new long[count];
            this.limitNs = limitNs;
        }

        @Override
        public void onFrame(long sequence, long timestamp, int price, int quantity, long now)
                throws IOException {
            long delay = now - timestamp;
            if (sequence != received + 1L || received == latency.length)
                throw new IOException("unexpected sequence: " + sequence);
            if (price <= 0 || quantity <= 0 || delay < 0 || delay > limitNs)
                throw new IOException("invalid payload/timestamp");
            latency[received++] = delay;
            lastReceive = now;
        }

        void finish() throws IOException {
            if (received != latency.length) throw new IOException("clean EOF but missing messages");
        }

        long percentile(double quantile) {
            return received == 0 ? -1 : latency[(int) Math.ceil(quantile * received) - 1];
        }
    }

    static final class Control {
        long start, sendEnd, sent, generatorCpu, receiverCpu;
    }

    record Result(Metrics metrics, Control control, long wallNs, long processCpuNs,
                  int receiveBuffer, int sendBuffer) {
    }

    static Result run(int count, int rate, boolean noDelay) throws Exception {
        if (count <= 0 || count > 1_000_000 || rate <= 0) throw new IllegalArgumentException("invalid count/rate");
        long timeoutMs = 15_000 + (long) Math.ceil(count * 1000.0 / rate);
        Metrics metrics = new Metrics(count, TimeUnit.MILLISECONDS.toNanos(timeoutMs));
        Control control = new Control();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        var threads = ManagementFactory.getThreadMXBean();
        if (!threads.isCurrentThreadCpuTimeSupported()) throw new IllegalStateException("CPU clock unavailable");
        threads.setThreadCpuTimeEnabled(true);
        var os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        try (ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.INET);
             SocketChannel sender = SocketChannel.open(StandardProtocolFamily.INET)) {
            server.bind(new InetSocketAddress("127.0.0.1", 0));
            sender.setOption(StandardSocketOptions.TCP_NODELAY, noDelay);
            sender.setOption(StandardSocketOptions.SO_SNDBUF, 1 << 20);
            sender.connect(server.getLocalAddress());
            try (SocketChannel receiver = server.accept()) {
                receiver.setOption(StandardSocketOptions.SO_RCVBUF, 1 << 20);
                int receiveBuffer = receiver.getOption(StandardSocketOptions.SO_RCVBUF);
                int sendBuffer = sender.getOption(StandardSocketOptions.SO_SNDBUF);
                ByteBuffer tx = ByteBuffer.allocateDirect(28);
                ByteBuffer rx = ByteBuffer.allocateDirect(8192);
                StreamingFrameDecoder decoder = new StreamingFrameDecoder(metrics);
                Thread reader = new Thread(() -> {
                    long cpu = threads.getCurrentThreadCpuTime();
                    try {
                        while (true) {
                            rx.clear();
                            int bytes = receiver.read(rx);
                            if (bytes == -1) {
                                decoder.endOfInput();
                                metrics.finish();
                                break;
                            }
                            rx.flip();
                            decoder.accept(rx);
                        }
                    } catch (Throwable ex) {
                        failure.compareAndSet(null, ex);
                        close(sender); // unblock a sender stalled by backpressure
                    } finally {
                        control.receiverCpu = threads.getCurrentThreadCpuTime() - cpu;
                    }
                }, "TcpFeedReceiver");
                Thread writer = new Thread(() -> {
                    long cpu = threads.getCurrentThreadCpuTime();
                    try {
                        control.start = System.nanoTime();
                        for (int seq = 1; seq <= count; seq++) {
                            long offset = (seq - 1L) * 1_000_000_000L / rate;
                            long remaining;
                            while ((remaining = offset - (System.nanoTime() - control.start)) > 0) {
                                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                                if (remaining > 100_000) LockSupport.parkNanos(remaining - 50_000);
                                else Thread.onSpinWait();
                            }
                            if (failure.get() != null) throw new IOException("receiver failed");
                            // Frame start: before encoding prefix/body and before its first write.
                            encode(tx, seq, System.nanoTime(), 10_000, 10);
                            writeFully(sender, tx);
                            control.sent++;
                        }
                        sender.shutdownOutput(); // EOF only after the entire final frame
                    } catch (Throwable ex) {
                        failure.compareAndSet(null, ex);
                        close(receiver);
                    } finally {
                        control.sendEnd = System.nanoTime();
                        control.generatorCpu = threads.getCurrentThreadCpuTime() - cpu;
                    }
                }, "TcpFeedGenerator");
                long wall = System.nanoTime(), cpu = os.getProcessCpuTime();
                reader.start();
                writer.start();
                try {
                    long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
                    joinUntil(writer, deadline);
                    joinUntil(reader, deadline);
                    if (writer.isAlive() || reader.isAlive()) throw new IOException("TCP worker timeout");
                } finally {
                    writer.interrupt();
                    reader.interrupt();
                    close(sender);
                    close(receiver);
                    writer.join(2000);
                    reader.join(2000);
                }
                if (failure.get() != null) throw new IOException("TCP run failed", failure.get());
                long elapsed = System.nanoTime() - wall, processCpu = os.getProcessCpuTime() - cpu;
                Arrays.sort(metrics.latency);
                return new Result(metrics, control, elapsed, processCpu,
                        receiveBuffer, sendBuffer);
            }
        }
    }

    private static void close(SocketChannel channel) {
        try {
            channel.close();
        } catch (IOException ignored) {
        }
    }

    private static void joinUntil(Thread worker, long deadline) throws InterruptedException {
        long remaining = deadline - System.nanoTime();
        if (remaining > 0) worker.join(Math.max(1, TimeUnit.NANOSECONDS.toMillis(remaining)));
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 3 || !(args[2].equals("true") || args[2].equals("false")))
            throw new IllegalArgumentException("Usage: <rate> <count> <TCP_NODELAY true|false>");
        int rate = Integer.parseInt(args[0]), count = Integer.parseInt(args[1]);
        if (count < 50_001 || count > 1_000_000 || rate <= 0) throw new IllegalArgumentException();
        boolean noDelay = Boolean.parseBoolean(args[2]);
        for (int i = 0; i < 2; i++) run(20_000, rate, noDelay);
        Result r = run(count, rate, noDelay);
        Metrics m = r.metrics();
        Control c = r.control();
        System.out.println("rate,nodelay,count,sent,received,missing,send_msg_s,receive_msg_s,p50_ns,p90_ns,p99_ns,p999_ns,max_ns,process_cpu_percent,generator_cpu_ns,receiver_cpu_ns,wall_ns,rcvbuf,sndbuf");
        System.out.printf(Locale.ROOT, "%d,%s,%d,%d,%d,%d,%.3f,%.3f,%d,%d,%d,%d,%d,%.3f,%d,%d,%d,%d,%d%n",
                rate, noDelay, count, c.sent, m.received, count - m.received,
                c.sent * 1e9 / (c.sendEnd - c.start), m.received * 1e9 / (m.lastReceive - c.start),
                m.percentile(.5), m.percentile(.9), m.percentile(.99), m.percentile(.999), m.percentile(1),
                100.0 * r.processCpuNs() / r.wallNs(), c.generatorCpu, c.receiverCpu, r.wallNs(),
                r.receiveBuffer(), r.sendBuffer());
    }
}
