package org.hft.simulation;

import java.util.ArrayDeque;
import java.util.function.Consumer;

/** Direct processing on trading owner. Results applied AFTER guarded send returns. */
final class DirectMode implements BenchmarkMode {
    private final BenchmarkExchange exchange;
    private final ArrayDeque<BenchmarkExchange.Response> responses = new ArrayDeque<>();
    DirectMode(SimulationConfiguration.Policy policy) { exchange = new BenchmarkExchange(policy); }
    public boolean offer(BenchmarkExchange.Request r) { responses.addLast(exchange.process(r, true)); return true; }
    public int poll(Consumer<BenchmarkExchange.Response> sink) {
        int n = 0; while (!responses.isEmpty()) { sink.accept(responses.removeFirst()); n++; } return n;
    }
    public int occupancy() { return responses.size(); }
    public long fullAttempts() { return 0; }
    public BenchmarkExchange.Authority authority() { return exchange.authority(); }
    public void close() { }
}
