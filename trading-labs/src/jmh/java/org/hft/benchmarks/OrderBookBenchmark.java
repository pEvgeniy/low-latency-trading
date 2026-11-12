package org.hft.benchmarks;

import java.util.Random;
import java.util.concurrent.TimeUnit;

import org.hft.experiments.orderbook.BookEvent;
import org.hft.experiments.orderbook.BookSnapshot;
import org.hft.experiments.orderbook.OrderBook;
import org.hft.experiments.orderbook.Side;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OperationsPerInvocation;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;

/**
 * Synthetic balanced churn: 200 temporary-order lifecycles, five events each.
 * Every batch restores all original orders, quantities, level totals and FIFO positions.
 * No per-invocation reset/allocation is needed outside the actual production mutations.
 * JMH op means one event, averaged over a 1,000-event invocation; not per-event latency.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Fork(3)
@Threads(1)
public class OrderBookBenchmark {
    private static final int INITIAL_ORDERS = 10_000;
    private static final int LEVELS_PER_SIDE = 50;
    private static final int BATCH_SIZE = 1_000;
    private static final long QUANTITY = 100;
    private static final long SEED = 20_261_017;

    private OrderBook book;
    private BookEvent[] events;

    @Setup(Level.Trial)
    public void setup() {
        book = new OrderBook();
        for (int i = 0; i < INITIAL_ORDERS; i++) {
            Side side = i % 2 == 0 ? Side.BUY : Side.SELL;
            long price = basePrice(side) + (i / 2) % LEVELS_PER_SIDE;
            book.apply(new BookEvent.Add(i + 1, side, price, QUANTITY));
        }

        Random random = new Random(SEED);
        events = new BookEvent[BATCH_SIZE];
        for (int cycle = 0; cycle < BATCH_SIZE / 5; cycle++) {
            Side side = random.nextBoolean() ? Side.BUY : Side.SELL;
            long price = basePrice(side) + random.nextInt(LEVELS_PER_SIDE);
            long replacementPrice = basePrice(side) + random.nextInt(LEVELS_PER_SIDE);
            long id = INITIAL_ORDERS + 1L + cycle * 2L;
            int offset = cycle * 5;
            events[offset] = new BookEvent.Add(id, side, price, QUANTITY);
            events[offset + 1] = new BookEvent.Execute(id, 25);
            events[offset + 2] = new BookEvent.CancelPartial(id, 25);
            events[offset + 3] = new BookEvent.Replace(id, id + 1, replacementPrice, QUANTITY);
            events[offset + 4] = new BookEvent.Delete(id + 1);
        }

        // Preflight outside measurement: validate repeatability including FIFO and ID reuse.
        BookSnapshot baseline = book.snapshot(Integer.MAX_VALUE);
        String baselineChecksum = book.checksum();
        long count = baseline.bids().stream().mapToLong(level -> level.orders().size()).sum()
                + baseline.asks().stream().mapToLong(level -> level.orders().size()).sum();
        if (count != INITIAL_ORDERS) {
            throw new IllegalStateException("expected 10,000 initial orders");
        }
        for (int repetition = 0; repetition < 2; repetition++) {
            applyBatch();
            if (!baseline.equals(book.snapshot(Integer.MAX_VALUE))
                    || !baselineChecksum.equals(book.checksum())) {
                throw new IllegalStateException("batch must restore the complete baseline state");
            }
        }
        for (BookSnapshot.Level level : baseline.bids()) {
            verifyIndex(level);
        }
        for (BookSnapshot.Level level : baseline.asks()) {
            verifyIndex(level);
        }
        for (long id = INITIAL_ORDERS + 1; id <= INITIAL_ORDERS + BATCH_SIZE / 5 * 2; id++) {
            if (book.find(id).isPresent()) {
                throw new IllegalStateException("temporary ID leaked from batch: " + id);
            }
        }
        System.out.println("# OrderBook workload: initialOrders=" + count + ", events=" + events.length
                + ", seed=" + SEED + ", baselineChecksum=" + baselineChecksum);
    }

    @Benchmark
    @OperationsPerInvocation(BATCH_SIZE)
    public OrderBook applyBatch() {
        for (BookEvent event : events) {
            book.apply(event);
        }
        return book;
    }

    private void verifyIndex(BookSnapshot.Level level) {
        for (var order : level.orders()) {
            if (!book.find(order.orderId()).orElseThrow().equals(order)) {
                throw new IllegalStateException("global index differs from baseline order");
            }
        }
    }

    private static long basePrice(Side side) {
        return side == Side.BUY ? 10_000 : 10_100;
    }
}
