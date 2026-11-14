package org.hft.simulation;

import org.openjdk.jmh.annotations.*;
import java.util.concurrent.TimeUnit;
import java.util.*;
import java.math.BigDecimal;
import org.hft.orderbook.*;
import org.hft.matching.*;
import org.hft.strategy.*;
import org.hft.risk.*;
import org.hft.orders.*;

@org.openjdk.jmh.annotations.BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class PipelineMicrobenchmarks {
    @State(Scope.Thread) public static class BookState {
        OrderBook book; BookEvent a = new BookEvent.Replace(1, 2, 10001, 10), b = new BookEvent.Replace(2, 1, 10000, 10);
        @Setup public void setup() { book = new OrderBook(); book.apply(new BookEvent.Add(1, Side.BUY, 10000, 10)); }
    }
    @Benchmark @OperationsPerInvocation(2) public OrderBook orderBookApply(BookState s) { s.book.apply(s.a); s.book.apply(s.b); return s.book; }
    @State(Scope.Thread) public static class StrategyState {
        MarketMakingStrategy strategy = new InventoryAwareStrategy();
        MarketSnapshot market = new MarketSnapshot("TEST", 9990, 10010, 0, 0, true);
        InventorySnapshot inventory = new InventorySnapshot(0, 0, 0, 0, 0);
        StrategyParameters parameters = StrategyParameters.defaults();
    }
    @Benchmark public QuoteDecision strategyEvaluation(StrategyState s) { return s.strategy.evaluate(s.market, s.inventory, s.parameters); }
    @State(Scope.Thread) public static class RiskState {
        PreTradeRiskManager risk;
        OrderCommand.New command = new OrderCommand.New("R", "TEST", OwnOrder.Side.BUY, 1, BigDecimal.valueOf(10000));
        // Fresh finite state avoids measuring ever-growing reservation history. Setup excluded from time,
        // but JMH gc profiler includes setup allocations: do not label its B/op as reserve-only B/op.
        @Setup(Level.Invocation) public void setup() {
            var budget = new RiskLimits.Budget(100, Long.MAX_VALUE, 100, Long.MAX_VALUE);
            risk = new PreTradeRiskManager(new RiskLimits(budget, Map.of("A", budget), Map.of("TEST", budget), 1000, 10_000_000), r -> OrderGateway.Outcome.SENT, () -> 0);
            risk.tradingReady(true); risk.marketData("TEST", new PreTradeRiskManager.MarketData(9990L * 10000, 10010L * 10000, 0, true));
        }
    }
    @Benchmark public RiskDecision riskReservation(RiskState s) { return s.risk.reserveNew("A", s.command); }
    @State(Scope.Thread) public static class MatchingState {
        @Param({"FIFO", "PRO_RATA"}) public String policy;
        MatchingEngine engine;
        MatchingCommand command = new MatchingCommand.NewOrder("TAKE", 3, "AGGRESSOR", MatchingOrder.Side.BUY, 10000, 10);
        @Setup(Level.Invocation) public void setup() {
            engine = new MatchingEngine("TEST", policy.equals("FIFO") ? new FifoAllocationPolicy() : new ProRataAllocationPolicy());
            engine.apply(new MatchingCommand.NewOrder("REST1", 1, "MAKER1", MatchingOrder.Side.SELL, 10000, 20)); engine.publishNext(batch -> {});
            engine.apply(new MatchingCommand.NewOrder("REST2", 2, "MAKER2", MatchingOrder.Side.SELL, 10000, 30)); engine.publishNext(batch -> {});
        }
    }
    @Benchmark public MatchResult matching(MatchingState s) { return s.engine.apply(s.command); }
}
