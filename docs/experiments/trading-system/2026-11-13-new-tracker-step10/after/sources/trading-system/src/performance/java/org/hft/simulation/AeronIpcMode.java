package org.hft.simulation;

import io.aeron.*;
import io.aeron.driver.*;
import org.agrona.concurrent.UnsafeBuffer;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;

/** Trading JVM embeds MediaDriver; separate Java process owns exchange. No clock subtraction across JVMs. */
final class AeronIpcMode implements BenchmarkMode {
    private final MediaDriver driver;
    private final Aeron aeron;
    private final Publication publication;
    private final Subscription subscription;
    private final Process peer;
    private final Path directory;
    private final Path authorityFile;
    private Consumer<BenchmarkExchange.Response> sink;
    private final FragmentAssembler assembler;
    private long full;
    private boolean closed;
    AeronIpcMode(Path output, SimulationConfiguration.Policy policy) throws Exception {
        Files.createDirectories(output);
        directory = Files.createTempDirectory("llt024-aeron-");
        authorityFile = output.resolve("authority.bin").toAbsolutePath();
        driver = MediaDriver.launch(new MediaDriver.Context().aeronDirectoryName(directory.toString()).dirDeleteOnStart(true)
                .dirDeleteOnShutdown(true).threadingMode(ThreadingMode.SHARED).ipcTermBufferLength(1024 * 1024));
        aeron = Aeron.connect(new Aeron.Context().aeronDirectoryName(directory.toString()));
        publication = aeron.addPublication("aeron:ipc", 24021);
        subscription = aeron.addSubscription("aeron:ipc", 24022);
        assembler = new FragmentAssembler((buffer, offset, length, header) -> {
            byte[] bytes = new byte[length]; buffer.getBytes(offset, bytes);
            try { sink.accept(BenchmarkWire.response(bytes)); } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        });
        String java = Path.of(System.getProperty("java.home"), "bin", System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
        var args = new ArrayList<>(List.of(java, "-Xms256m", "-Xmx768m", "--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED",
                "-Dllt.exchangeDelayNanos=" + Long.getLong("llt.exchangeDelayNanos", 0L)));
        if (Boolean.getBoolean("llt.diagnostic")) {
            args.add("-XX:StartFlightRecording=filename=" + output.resolve("exchange-profile.jfr").toAbsolutePath() + ",settings=profile,dumponexit=true");
            args.add("-Xlog:gc*:file=" + output.resolve("exchange-gc.log").toAbsolutePath() + ":time,uptime,level,tags");
        }
        args.addAll(List.of("-cp", System.getProperty("java.class.path"), ExchangeBenchmarkMain.class.getName(), directory.toString(), policy.name(), authorityFile.toString()));
        peer = new ProcessBuilder(args).redirectErrorStream(true).redirectOutput(output.resolve("exchange.log").toFile()).start();
        long deadline = System.nanoTime() + 30_000_000_000L;
        while (!publication.isConnected() || !subscription.isConnected()) {
            healthy(); if (System.nanoTime() > deadline) { close(); throw new IllegalStateException("Aeron connect timeout"); }
            Thread.sleep(1);
        }
    }
    private void healthy() { if (!peer.isAlive()) throw new IllegalStateException("exchange process exit=" + peer.exitValue()); }
    public boolean offer(BenchmarkExchange.Request r) {
        healthy(); byte[] bytes = BenchmarkWire.request(r);
        long result = publication.offer(new UnsafeBuffer(bytes));
        if (result > 0) return true;
        full++;
        if (result == Publication.CLOSED || result == Publication.MAX_POSITION_EXCEEDED) throw new IllegalStateException("Aeron offer " + result);
        return false;
    }
    public int poll(Consumer<BenchmarkExchange.Response> consumer) { healthy(); sink = consumer; return subscription.poll(assembler, 64); }
    public int occupancy() { return -1; } // publication bytes are not queue event count
    public long fullAttempts() { return full; }
    public BenchmarkExchange.Authority authority() throws Exception {
        var barrier = new BenchmarkExchange.Request(-3, 0, -3, null); long deadline = System.nanoTime() + 30_000_000_000L;
        while (!offer(barrier)) { if (System.nanoTime() > deadline) throw new IllegalStateException("authority offer timeout"); Thread.onSpinWait(); }
        boolean[] done = {false};
        while (!done[0]) {
            poll(r -> { if (r.id() != -3) throw new IllegalStateException("undrained response"); done[0] = true; });
            if (System.nanoTime() > deadline) throw new IllegalStateException("authority timeout");
        }
        return BenchmarkWire.authority(Files.readAllBytes(authorityFile));
    }
    public void close() throws Exception {
        if (closed) return; closed = true;
        try {
            if (peer.isAlive()) {
                byte[] stop = BenchmarkWire.request(new BenchmarkExchange.Request(-4, 0, -4, null));
                publication.offer(new UnsafeBuffer(stop));
                if (!peer.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) { peer.destroy(); if (!peer.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) peer.destroyForcibly(); }
            }
        } finally { subscription.close(); publication.close(); aeron.close(); driver.close(); }
    }
}
