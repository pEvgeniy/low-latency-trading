package org.hft.benchmarks;

import java.util.Random;
import java.util.concurrent.TimeUnit;

import org.hft.experiments.orderbook.BookEvent;
import org.hft.experiments.orderbook.BookSnapshot;
import org.hft.experiments.orderbook.Order;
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
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;

/** Public OrderBook API scenarios; these are not direct hash-table microbenchmarks. */
@State(Scope.Thread)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Fork(3)
@Threads(1)
public class OrderBookScenarioBenchmark {
    private static final int INITIAL_ORDERS = 10_000;
    private static final int BATCH_SIZE = 1_000;
    private static final long SEED = 20_261_017;

    private OrderBook book;
    private long[] queries;
    private BookEvent[] churn;
    private BookSnapshot baseline;
    private String baselineChecksum;
    private long expectedLookupSum;

    @Setup(Level.Trial)
    public void setup() throws ReflectiveOperationException {
        book = new OrderBook();
        for (int i = 0; i < INITIAL_ORDERS; i++) {
            Side side = i % 2 == 0 ? Side.BUY : Side.SELL;
            long price = (side == Side.BUY ? 10_000 : 10_100) + (i / 2) % 50;
            book.apply(new BookEvent.Add(i + 1, side, price, 100));
        }
        baseline = book.snapshot(Integer.MAX_VALUE);
        baselineChecksum = book.checksum();
        Random random = new Random(SEED);
        queries = new long[BATCH_SIZE];
        for (int i = 0; i < BATCH_SIZE; i++) {
            boolean hit = i % 2 == 0;
            long id = hit ? 1 + random.nextInt(INITIAL_ORDERS)
                    : INITIAL_ORDERS + 1L + random.nextInt(INITIAL_ORDERS);
            queries[i] = id;
            if (hit) expectedLookupSum += id;
        }
        // Shuffle once; measured lookup has exactly 500 hits and 500 misses.
        for (int i = queries.length - 1; i > 0; i--) {
            int other = random.nextInt(i + 1);
            long value = queries[i];
            queries[i] = queries[other];
            queries[other] = value;
        }
        churn = new BookEvent[BATCH_SIZE];
        for (int pair = 0; pair < BATCH_SIZE / 2; pair++) {
            Side side = random.nextBoolean() ? Side.BUY : Side.SELL;
            long price = (side == Side.BUY ? 10_000 : 10_100) + random.nextInt(50);
            long id = INITIAL_ORDERS + 1L + pair;
            churn[pair * 2] = new BookEvent.Add(id, side, price, 100);
            churn[pair * 2 + 1] = new BookEvent.Delete(id);
        }
        if (lookupHeavy() != expectedLookupSum) throw new IllegalStateException("lookup checksum mismatch");
        for (int repeat = 0; repeat < 2; repeat++) {
            churnHeavy();
            verifyBaseline();
        }
        var index = OrderBook.class.getDeclaredField("levelsByOrderId");
        index.setAccessible(true);
        Object actualIndex = index.get(book);
        // Reflection and diagnostics are strictly outside measured code.
        System.out.println("# Scenario workload: index=" + actualIndex.getClass().getName()
                + ", source=" + OrderBook.class.getProtectionDomain().getCodeSource().getLocation()
                + ", seed=" + SEED + ", initialOrders=" + INITIAL_ORDERS
                + ", queries=1000,hits=500,misses=500,churnEvents=1000"
                + ", lookupSum=" + expectedLookupSum + ", baselineChecksum=" + baselineChecksum);
    }

    @Benchmark
    @OperationsPerInvocation(BATCH_SIZE)
    public long lookupHeavy() {
        long sum = 0;
        for (long id : queries) {
            Order order = book.find(id).orElse(null);
            if (order != null) sum += order.orderId();
        }
        return sum;
    }

    @Benchmark
    @OperationsPerInvocation(BATCH_SIZE)
    public OrderBook churnHeavy() {
        for (BookEvent event : churn) book.apply(event);
        return book;
    }

    @TearDown(Level.Trial)
    public void verifyBaseline() {
        if (!baseline.equals(book.snapshot(Integer.MAX_VALUE))) {
            throw new IllegalStateException("book state/FIFO changed after batch");
        }
        if (!baselineChecksum.equals(book.checksum())) throw new IllegalStateException("book checksum changed");
        for (BookSnapshot.Level level : baseline.bids()) verifyIndex(level);
        for (BookSnapshot.Level level : baseline.asks()) verifyIndex(level);
        for (long id = INITIAL_ORDERS + 1L; id <= INITIAL_ORDERS + BATCH_SIZE / 2; id++) {
            if (book.find(id).isPresent()) throw new IllegalStateException("temporary ID leaked: " + id);
        }
    }

    private void verifyIndex(BookSnapshot.Level level) {
        for (Order order : level.orders()) {
            if (!book.find(order.orderId()).orElseThrow().equals(order)) {
                throw new IllegalStateException("baseline index mismatch: " + order.orderId());
            }
        }
    }
}
