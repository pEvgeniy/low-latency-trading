package org.hft.simulation;

import java.util.function.Consumer;

/** Two processing owners, bounded immutable payload handoff in each direction. */
final class SpscMode implements BenchmarkMode {
    private final PerformanceRing<BenchmarkExchange.Request> requests;
    private final PerformanceRing<BenchmarkExchange.Response> responses;
    private final Thread worker;
    private volatile boolean stop;
    private volatile Throwable failure;
    private volatile BenchmarkExchange.Authority authority;
    private long full;
    volatile long responseFull, allocatedBytes;
    SpscMode(int capacity, SimulationConfiguration.Policy policy) {
        requests = new PerformanceRing<>(capacity); responses = new PerformanceRing<>(capacity);
        worker = new Thread(() -> run(policy), "benchmark-matching"); worker.start();
    }
    private void run(SimulationConfiguration.Policy policy) {
        try {
            var exchange = new BenchmarkExchange(policy);
            long before = ProcessCounters.allocated();
            while (!stop) {
                var request = requests.poll();
                if (request == null) { Thread.onSpinWait(); continue; }
                if (request.id() == -5) before = ProcessCounters.allocated();
                var result = exchange.process(request, true);
                while (!responses.offer(result)) {
                    responseFull++;
                    if (stop) return;
                    Thread.onSpinWait();
                }
            }
            allocatedBytes = ProcessCounters.allocated() - before;
            authority = exchange.authority();
        } catch (Throwable e) { failure = e; }
    }
    private void healthy() { if (failure != null) throw new IllegalStateException("matching worker", failure); }
    public boolean offer(BenchmarkExchange.Request r) { healthy(); if (requests.offer(r)) return true; full++; return false; }
    public int poll(Consumer<BenchmarkExchange.Response> sink) {
        healthy(); int n = 0;
        for (int i = 0; i < 64; i++) { var r = responses.poll(); if (r == null) break; sink.accept(r); n++; }
        return n;
    }
    public int occupancy() { return Math.max(requests.size(), responses.size()); }
    public long fullAttempts() { return full + responseFull; }
    public BenchmarkExchange.Authority authority() throws Exception { close(); return authority; }
    public void close() throws InterruptedException {
        stop = true; worker.join(30_000); if (worker.isAlive()) throw new IllegalStateException("SPSC shutdown timeout"); healthy();
    }
}
