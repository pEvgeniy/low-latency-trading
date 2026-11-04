package org.hft.benchmarks.transport;

import java.io.*;
import java.nio.file.*;
import java.util.*;

final class CsvReporter implements AutoCloseable {
    static final String HEADER = "experiment,transport,producers,batch,fork,trial,phase,elapsed_ns,throughput_msg_s,full_attempts,consumed,lost,duplicates,ordering_violations,payload_violations,total_allocated_bytes,total_cpu_ns,gc_count,gc_ms";
    static final String WORKERS = "experiment,transport,producers,batch,fork,trial,phase,worker,allocated_bytes,cpu_ns,sent,full_attempts,start_ns,end_ns";
    final PrintWriter trials, allocations, gc;

    CsvReporter(Path dir) throws IOException {
        trials = writer(dir.resolve("trials.csv"));
        allocations = writer(dir.resolve("allocations.csv"));
        gc = writer(dir.resolve("gc.csv"));
        trials.println(HEADER);
        allocations.println(WORKERS);
        gc.println("experiment,transport,producers,batch,fork,trial,phase,gc_count,gc_ms");
    }
    static PrintWriter writer(Path path) throws IOException {
        return new PrintWriter(Files.newBufferedWriter(path, StandardOpenOption.CREATE_NEW));
    }
    void write(String experiment, TransportAdapter.Kind kind, int producers, int batch,
               int fork, int trial, BenchmarkCoordinator.Result r) throws IOException {
        String prefix = experiment + "," + kind + "," + producers + "," + batch + "," + fork + "," + trial
                + "," + (trial < 5 ? "warmup" : "measurement");
        trials.println(prefix + "," + r.elapsed() + "," + r.throughput() + "," + r.full() + "," + r.consumed()
                + ",0,0,0,0," + MetricsCollector.value(r.bytes()) + "," + MetricsCollector.value(r.cpu())
                + "," + MetricsCollector.value(r.gcCount()) + "," + MetricsCollector.value(r.gcMillis()));
        for (int i = 0; i < r.workers().length; i++) {
            var w = r.workers()[i];
            allocations.println(prefix + "," + (i == producers ? "consumer" : "producer-" + i)
                    + "," + MetricsCollector.value(w.bytes) + "," + MetricsCollector.value(w.cpu)
                    + "," + w.sent + "," + w.full + "," + w.start + "," + w.end);
        }
        gc.println(prefix + "," + MetricsCollector.value(r.gcCount()) + "," + MetricsCollector.value(r.gcMillis()));
        trials.flush(); allocations.flush(); gc.flush();
        if (trials.checkError() || allocations.checkError() || gc.checkError()) throw new IOException("CSV write failed");
    }
    public void close() { trials.close(); allocations.close(); gc.close(); }

    static void combine(Path raw, List<String> ids) throws IOException {
        for (String name : List.of("trials.csv", "allocations.csv", "gc.csv")) {
            List<String> main = new ArrayList<>(), batching = new ArrayList<>();
            for (String id : ids) {
                List<String> rows = Files.readAllLines(raw.resolve(id).resolve(name));
                if (name.equals("trials.csv") && rows.size() != 16) throw new IOException("incomplete fork " + id);
                if (main.isEmpty()) { main.add(rows.getFirst()); batching.add(rows.getFirst()); }
                for (String row : rows.subList(1, rows.size())) {
                    if (row.startsWith("main,")) main.add(row); else batching.add(row);
                }
            }
            Files.write(raw.resolve(name), main, StandardOpenOption.CREATE_NEW);
            Files.write(raw.resolve(name.equals("trials.csv") ? "agrona-batching.csv" : "batching-" + name),
                    batching, StandardOpenOption.CREATE_NEW);
        }
        if (Files.readAllLines(raw.resolve("trials.csv")).size() != 481
                || Files.readAllLines(raw.resolve("agrona-batching.csv")).size() != 61)
            throw new IOException("incomplete experiment");
    }
}
