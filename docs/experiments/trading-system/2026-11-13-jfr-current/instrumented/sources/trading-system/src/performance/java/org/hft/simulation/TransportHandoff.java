package org.hft.simulation;

import io.aeron.*;
import io.aeron.driver.*;
import org.agrona.concurrent.UnsafeBuffer;
import java.nio.file.*;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Isolated sequence-validated echo, no trading work. Exactly one caller/producer.
 * SPSC leases one reusable token until the reply returns ownership; it is never mutated in flight.
 * IPC copies an 8-byte sequence in each direction. RTT is timed by the caller/JMH, never across JVM clocks.
 */
public final class TransportHandoff implements AutoCloseable {
    public enum Mode { SPSC, AERON_IPC }
    private static final class Token { long sequence; }
    private final Mode mode;
    private final PerformanceRing<Token> requests = new PerformanceRing<>(1024), responses = new PerformanceRing<>(1024);
    private final Token token = new Token();
    private final UnsafeBuffer bytes = new UnsafeBuffer(new byte[8]);
    private Thread worker;
    private volatile boolean stop;
    private volatile Throwable failure;
    private MediaDriver driver;
    private Aeron aeron;
    private Publication publication;
    private Subscription subscription;
    private Process peer;
    private long sequence;
    private int spins;
    private boolean replied, closed;
    private final io.aeron.logbuffer.FragmentHandler reply = (buffer, offset, length, header) -> {
        if (length != 8 || buffer.getLong(offset) != sequence) throw new IllegalStateException("handoff reply sequence");
        replied = true;
    };
    public TransportHandoff(Mode mode, Path output) throws Exception {
        this.mode = java.util.Objects.requireNonNull(mode);
        java.util.Objects.requireNonNull(output);
        if (mode == Mode.SPSC) {
            worker = new Thread(this::echo, "handoff-spsc"); worker.start();
        } else {
            Files.createDirectories(output);
            Path root = Files.createTempDirectory(output, "llt-handoff-");
            String directory = root.resolve("aeron").toString();
            try {
                driver = MediaDriver.launch(new MediaDriver.Context().aeronDirectoryName(directory).dirDeleteOnStart(true)
                        .dirDeleteOnShutdown(true).threadingMode(ThreadingMode.SHARED).ipcTermBufferLength(1024 * 1024));
                aeron = Aeron.connect(new Aeron.Context().aeronDirectoryName(directory));
                publication = aeron.addPublication("aeron:ipc", 24201);
                subscription = aeron.addSubscription("aeron:ipc", 24202);
                String java = Path.of(System.getProperty("java.home"), "bin", System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
                peer = new ProcessBuilder(List.of(java, "-Xms256m", "-Xmx768m", "--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED",
                        "-cp", System.getProperty("java.class.path"), PeerMain.class.getName(), directory))
                        .redirectErrorStream(true).redirectOutput(root.resolve("peer.log").toFile()).start();
                long deadline = System.nanoTime() + 30_000_000_000L;
                while (!publication.isConnected() || !subscription.isConnected()) idle(deadline);
            } catch (Exception e) {
                try { close(); } catch (Exception cleanup) { e.addSuppressed(cleanup); }
                throw e;
            }
        }
    }
    private void echo() {
        long expected = 1;
        try {
            while (!stop) {
                Token received = requests.poll();
                if (received == null) { Thread.onSpinWait(); continue; }
                if (received.sequence != expected++) throw new IllegalStateException("handoff request sequence");
                while (!responses.offer(received)) { if (stop) return; Thread.onSpinWait(); }
                // No reads of the leased token after response publication. Caller may now receive/reuse it.
            }
        } catch (Throwable e) { failure = e; }
    }
    private void idle(long deadline) {
        if (failure != null) throw new IllegalStateException("echo worker", failure);
        if ((++spins & 1023) == 0) {
            if (System.nanoTime() > deadline) throw new IllegalStateException("handoff timeout");
            if (peer != null && !peer.isAlive()) throw new IllegalStateException("echo process exit=" + peer.exitValue());
        }
        Thread.onSpinWait();
    }
    public long roundTrip() {
        if (closed) throw new IllegalStateException("closed");
        long value = ++sequence, deadline = System.nanoTime() + 30_000_000_000L;
        if (mode == Mode.SPSC) {
            token.sequence = value;
            while (!requests.offer(token)) idle(deadline);
            Token received;
            while ((received = responses.poll()) == null) idle(deadline);
            if (received != token || received.sequence != value) throw new IllegalStateException("SPSC echo payload");
        } else {
            bytes.putLong(0, value); replied = false;
            for (;;) {
                long result = publication.offer(bytes, 0, 8);
                if (result > 0) break;
                fatal(result); idle(deadline);
            }
            while (!replied) { subscription.poll(reply, 1); if (!replied) idle(deadline); }
        }
        return value;
    }
    private static void fatal(long result) {
        if (result == Publication.CLOSED || result == Publication.MAX_POSITION_EXCEEDED) throw new IllegalStateException("echo offer=" + result);
    }
    public void close() throws Exception {
        if (closed) return; closed = true; stop = true;
        try {
            if (worker != null) { worker.join(10_000); if (worker.isAlive()) throw new IllegalStateException("echo thread shutdown"); }
            if (peer != null && peer.isAlive()) {
                bytes.putLong(0, Long.MIN_VALUE);
                if (publication != null && !publication.isClosed()) publication.offer(bytes, 0, 8);
                if (!peer.waitFor(3, TimeUnit.SECONDS)) { peer.destroyForcibly(); if (!peer.waitFor(3, TimeUnit.SECONDS)) throw new IllegalStateException("echo process shutdown"); }
            }
        } finally {
            if (subscription != null) subscription.close();
            if (publication != null) publication.close();
            if (aeron != null) aeron.close();
            if (driver != null) driver.close();
        }
    }
    /** Exchange-side echo process; additional Aeron agent threads are infrastructure, not business owners. */
    public static final class PeerMain {
        public static void main(String[] args) {
            try (var aeron = Aeron.connect(new Aeron.Context().aeronDirectoryName(args[0]));
                 var pub = aeron.addPublication("aeron:ipc", 24202);
                 var sub = aeron.addSubscription("aeron:ipc", 24201)) {
                long[] expected = {1}; boolean[] stop = {false};
                io.aeron.logbuffer.FragmentHandler echo = (buffer, offset, length, header) -> {
                    if (length != 8) throw new IllegalStateException("echo frame length");
                    long value = buffer.getLong(offset);
                    if (value == Long.MIN_VALUE) { stop[0] = true; return; }
                    if (value != expected[0]++) throw new IllegalStateException("IPC request sequence");
                    long deadline = System.nanoTime() + 30_000_000_000L;
                    for (;;) {
                        long result = pub.offer(buffer, offset, 8);
                        if (result > 0) return;
                        fatal(result);
                        if (System.nanoTime() > deadline) throw new IllegalStateException("echo response timeout");
                        Thread.onSpinWait();
                    }
                };
                long last = System.nanoTime(); int idle = 0;
                while (!stop[0]) {
                    if (sub.poll(echo, 1) > 0) last = System.nanoTime();
                    else if ((++idle & 1023) == 0 && System.nanoTime() - last > 120_000_000_000L) throw new IllegalStateException("echo idle timeout");
                    Thread.onSpinWait();
                }
            }
        }
    }
}
