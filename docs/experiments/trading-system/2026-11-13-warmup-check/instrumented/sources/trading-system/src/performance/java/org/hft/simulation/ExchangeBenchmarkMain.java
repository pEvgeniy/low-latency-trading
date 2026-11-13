package org.hft.simulation;

import io.aeron.*;
import org.agrona.concurrent.UnsafeBuffer;
import java.nio.file.*;
import java.util.*;

public final class ExchangeBenchmarkMain {
    public static void main(String[] args) throws Exception {
        var exchange = new BenchmarkExchange(SimulationConfiguration.Policy.valueOf(args[1]));
        Path authority = Path.of(args[2]); boolean[] stop = {false};
        long[] full = {0}, before = {ProcessCounters.allocated()}; long[][] gc = {ProcessCounters.gc()};
        try (var aeron = Aeron.connect(new Aeron.Context().aeronDirectoryName(args[0]));
             var pub = aeron.addPublication("aeron:ipc", 24022);
             var sub = aeron.addSubscription("aeron:ipc", 24021)) {
            var assembler = new FragmentAssembler((buffer, offset, length, header) -> {
                try {
                    byte[] bytes = new byte[length]; buffer.getBytes(offset, bytes);
                    var request = BenchmarkWire.request(bytes);
                    if (request.id() == -5) { before[0] = ProcessCounters.allocated(); gc[0] = ProcessCounters.gc(); full[0] = 0; }
                    if (request.id() == -4) { stop[0] = true; return; }
                    BenchmarkExchange.Response response;
                    if (request.id() == -3) {
                        long allocation = ProcessCounters.allocated() - before[0]; long[] afterGc = ProcessCounters.gc();
                        Files.write(authority, BenchmarkWire.authority(exchange.authority()));
                        Files.writeString(Path.of(authority + ".metrics"), "allocatedBytes=" + allocation + "\ngcCount=" + (afterGc[0] - gc[0][0])
                                + "\ngcMillis=" + (afterGc[1] - gc[0][1]) + "\nresponseFull=" + full[0] + "\n");
                        response = new BenchmarkExchange.Response(-3, -1, 0, List.of());
                    } else response = exchange.process(request, false);
                    var encoded = new UnsafeBuffer(BenchmarkWire.response(response));
                    long deadline = System.nanoTime() + 30_000_000_000L;
                    while (true) {
                        long result = pub.offer(encoded);
                        if (result > 0) break;
                        full[0]++;
                        if (result == Publication.CLOSED || result == Publication.MAX_POSITION_EXCEEDED || System.nanoTime() > deadline)
                            throw new IllegalStateException("response offer=" + result);
                        Thread.onSpinWait();
                    }
                } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
            });
            long last = System.nanoTime();
            while (!stop[0]) {
                if (sub.poll(assembler, 64) != 0) last = System.nanoTime(); else Thread.onSpinWait();
                if (System.nanoTime() - last > 120_000_000_000L) throw new IllegalStateException("exchange idle timeout");
            }
        }
    }
}
