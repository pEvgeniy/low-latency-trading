package org.hft.benchmarks.transport;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

final class BenchmarkCoordinator {
    static final long MESSAGES = 10_000_000;
    static final int TIMEOUT_SECONDS = 120;
    final MetricsCollector metrics = new MetricsCollector();

    static final class Worker {
        long start, end, bytes = -1, cpu = -1, full, sent;
    }
    record Result(long elapsed, long consumed, Worker[] workers, long gcCount, long gcMillis) {
        double throughput() { return consumed * 1e9 / elapsed; }
        long full() { long total = 0; for (Worker w : workers) total += w.full; return total; }
        long bytes() {
            long total = 0;
            for (Worker w : workers) { if (w.bytes < 0) return -1; total += w.bytes; }
            return total;
        }
        long cpu() {
            long total = 0;
            for (Worker w : workers) { if (w.cpu < 0) return -1; total += w.cpu; }
            return total;
        }
    }

    Result run(TransportAdapter.Kind kind, int producers, long messages, int batch) throws Exception {
        return run(kind, producers, messages, batch, TIMEOUT_SECONDS);
    }

    Result run(TransportAdapter.Kind kind, int producers, long messages, int batch, int timeoutSeconds) throws Exception {
        CorrectnessValidator validator = new CorrectnessValidator(producers, messages);
        TransportAdapter adapter = TransportAdapter.create(kind, validator, batch);
        Worker[] workers = new Worker[producers + 1];
        Thread[] threads = new Thread[workers.length];
        CountDownLatch ready = new CountDownLatch(workers.length), gate = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(workers.length);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        for (int i = 0; i < threads.length; i++) {
            int id = i;
            Worker w = workers[i] = new Worker();
            threads[i] = new Thread(() -> {
                try {
                    // Resolve/prime management calls before the gate, on each fresh platform thread.
                    for (int j = 0; j < 100; j++) { metrics.bytes(); metrics.cpuNanos(); }
                    ready.countDown();
                    if (!gate.await(timeoutSeconds, TimeUnit.SECONDS)) throw new IllegalStateException("start timeout");
                    TransportAdapter.checkInterrupted();
                    long bytesBefore = metrics.bytes(), cpuBefore = metrics.cpuNanos();
                    long full = 0, sent = 0;
                    w.start = System.nanoTime();
                    if (id == producers) adapter.consume();
                    else {
                        for (long sequence = 0; sequence < validator.perProducer; sequence++) {
                            if ((sequence & 1023) == 0) TransportAdapter.checkInterrupted();
                            long bid = ((long) id << 32) | sequence;
                            full += adapter.send(bid, bid + 1);
                            sent++;
                        }
                    }
                    w.end = System.nanoTime();
                    long cpuAfter = metrics.cpuNanos(), bytesAfter = metrics.bytes();
                    w.cpu = MetricsCollector.delta(cpuBefore, cpuAfter);
                    w.bytes = MetricsCollector.delta(bytesBefore, bytesAfter);
                    w.full = full;
                    w.sent = sent;
                } catch (Throwable ex) {
                    failure.compareAndSet(null, ex);
                    // Error path only; no shared metric increments in transfer loops.
                    for (Thread thread : threads) if (thread != null) thread.interrupt();
                    adapter.close();
                } finally { done.countDown(); }
            }, id == producers ? "transport-consumer" : "transport-producer-" + id);
            threads[i].setDaemon(true); // Parent fork still enforces a hard process deadline.
        }
        boolean complete = false;
        try {
            for (Thread thread : threads) thread.start();
            if (!ready.await(timeoutSeconds, TimeUnit.SECONDS)) throw new IllegalStateException("ready timeout");
            var gcBefore = MetricsCollector.gc();
            gate.countDown();
            if (!done.await(timeoutSeconds, TimeUnit.SECONDS)) throw new IllegalStateException("trial timeout");
            var gcAfter = MetricsCollector.gc();
            if (failure.get() != null) throw new IllegalStateException("worker failure", failure.get());
            validator.verify();
            long first = Long.MAX_VALUE, last = Long.MIN_VALUE;
            for (int i = 0; i < workers.length; i++) {
                Worker w = workers[i];
                if (i < producers && w.sent != validator.perProducer) throw new IllegalStateException("producer count");
                if (w.end <= w.start) throw new IllegalStateException("invalid timer");
                first = Math.min(first, w.start);
                last = Math.max(last, w.end);
            }
            complete = true;
            return new Result(last - first, validator.consumed, workers,
                    MetricsCollector.delta(gcBefore.count(), gcAfter.count()),
                    MetricsCollector.delta(gcBefore.millis(), gcAfter.millis()));
        } finally {
            gate.countDown();
            adapter.close();
            for (Thread thread : threads) thread.interrupt();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            for (Thread thread : threads) {
                long remaining = deadline - System.nanoTime();
                if (remaining > 0) TimeUnit.NANOSECONDS.timedJoin(thread, remaining);
                if (thread.isAlive()) throw new IllegalStateException("shutdown timeout: " + thread.getName());
            }
            if (!complete) System.err.println("FAIL " + kind + " " + producers + "P; no successful trial emitted");
        }
    }

    static void preflight() throws Exception {
        BenchmarkCoordinator coordinator = new BenchmarkCoordinator();
        for (var kind : TransportAdapter.Kind.values()) {
            capacity(kind);
            for (int producers : new int[]{1, 4}) coordinator.run(kind, producers, 100_000, 1);
            System.out.println("PREFLIGHT PASS " + kind + " capacity + 1P/4P x 100000 + repeated wrap");
        }
        coordinator.run(TransportAdapter.Kind.AGRONA, 4, 100_000, 32);
    }

    static void capacity(TransportAdapter.Kind kind) {
        int expected = kind == TransportAdapter.Kind.AGRONA ? (32 * 1024) / 24 : 1024;
        // Agrona aligns a 16-byte payload + 8-byte header to 24 bytes.
        CorrectnessValidator validator = new CorrectnessValidator(1, expected);
        try (TransportAdapter adapter = TransportAdapter.create(kind, validator, 1)) {
            for (int i = 0; i < expected; i++)
                if (!adapter.tryOffer(i, i + 1L)) throw new IllegalStateException("premature FULL " + kind);
            if (adapter.tryOffer(expected, expected + 1L)) throw new IllegalStateException("missing FULL " + kind);
            adapter.consume();
            validator.verify();
        }
    }
}
