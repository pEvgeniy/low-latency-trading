package org.hft.simulation;

import java.util.function.Consumer;

interface BenchmarkMode extends AutoCloseable {
    boolean offer(BenchmarkExchange.Request request);
    int poll(Consumer<BenchmarkExchange.Response> sink);
    int occupancy();
    long fullAttempts();
    BenchmarkExchange.Authority authority() throws Exception;
    @Override void close() throws Exception;
}
