package org.hft.simulation;

import org.hft.matching.*;
import org.hft.orders.OrderCommand;
import org.hft.marketdata.MatchingMarketData;
import org.hft.orderbook.BookSnapshot;
import java.util.*;

/** Same LLT-024.1 exchange/engine in every mode. All access belongs to the matching owner. */
final class BenchmarkExchange {
    record Request(long id, long enqueued, long externalIndex, OrderCommand order) { }
    record Response(long id, long queueWait, long matchingNanos, List<SimulatedExchange.Publication> publications) { }
    record Authority(BookSnapshot book, List<MatchingOrder> orders, List<SimulatedExchange.Execution> executions) { }
    private final List<SimulatedExchange.Publication> batch = new ArrayList<>();
    final SimulatedExchange exchange;
    BenchmarkExchange(SimulationConfiguration.Policy policy) {
        exchange = new SimulatedExchange(policy == SimulationConfiguration.Policy.FIFO ? new FifoAllocationPolicy() : new ProRataAllocationPolicy(), batch::add);
    }
    Response process(Request r, boolean sameClock) {
        batch.clear();
        long begin = System.nanoTime();
        long delay = Long.getLong("llt.exchangeDelayNanos", 0L);
        if (delay > 0 && r.id() != -5) java.util.concurrent.locks.LockSupport.parkNanos(delay);
        if (r.id() == -5) { /* untimed measurement gate */ }
        else if (r.order() != null) exchange.receive(r.order());
        else if (r.externalIndex() == -1) {
            exchange.external(new MatchingCommand.NewOrder("SEED-B", 1, "EXT", MatchingOrder.Side.BUY, 9990, 1_000_000));
            exchange.external(new MatchingCommand.NewOrder("SEED-A", 2, "EXT", MatchingOrder.Side.SELL, 10010, 1_000_000));
        } else {
            long i = r.externalIndex();
            // Alternating marketable external orders generate REAL fills of resting own quotes.
            boolean buy = (i & 1) == 0;
            exchange.external(new MatchingCommand.NewOrder("EXT" + i, 10 + i, "EXT", buy ? MatchingOrder.Side.BUY : MatchingOrder.Side.SELL,
                    buy ? 20000 : 1, 1));
        }
        return new Response(r.id(), sameClock ? begin - r.enqueued() : -1, System.nanoTime() - begin, List.copyOf(batch));
    }
    Authority authority() {
        exchange.engine.assertInvariants();
        return new Authority(MatchingMarketData.project(exchange.engine.snapshot()), exchange.ownOrders(), exchange.executions());
    }
}
