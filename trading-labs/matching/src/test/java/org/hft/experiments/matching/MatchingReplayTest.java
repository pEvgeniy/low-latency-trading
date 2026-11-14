package org.hft.experiments.matching;

import org.hft.experiments.fix.ExecutionJournal;
import org.hft.experiments.matching.adapters.MarketDataOutputAdapter;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

import static org.hft.experiments.matching.MatchingOrder.Side.*;
import static org.hft.experiments.matching.MatchingTest.n;
import static org.junit.jupiter.api.Assertions.*;

class MatchingReplayTest {
    @Test void replay2753CommandsTwiceMatchesFullEventsIdsJournalsL3FifoAndL2() {
        var commands = new ArrayList<MatchingCommand>();
        for (int cycle = 0; cycle < 250; cycle++) {
            long id = cycle * 10L;
            commands.add(n(id + 1, SELL, 101, 30)); commands.add(n(id + 2, SELL, 101, 70));
            commands.add(n(id + 3, SELL, 102, 40)); commands.add(n(id + 4, BUY, 102, 120));
            commands.add(new MatchingCommand.ReplaceOrder("Ra" + id, id + 3, "S", 102, 30));
            commands.add(n(id + 5, SELL, 102, 15));
            commands.add(new MatchingCommand.ReplaceOrder("Rb" + id, id + 3, "S", 102, 35));
            commands.add(n(id + 6, BUY, 102, 20)); commands.add(n(id + 7, BUY, 100, 5));
            commands.add(new MatchingCommand.ReplaceOrder("Rc" + id, id + 3, "S", 99, 35));
            commands.add(new MatchingCommand.CancelOrder("C" + id, id + 3, "S"));
        }
        commands.add(n(3001, BUY, 98, 10)); commands.add(n(3002, BUY, 98, 15));
        commands.add(n(3003, SELL, 103, 20));
        assertEquals(2753, commands.size());
        var first = replay(commands); var second = replay(commands);
        assertEquals(first.engine.snapshot(), second.engine.snapshot());
        // MatchResult equality includes every ordered event, order snapshot, batch/event/trade ID.
        assertEquals(first.results, second.results);
        assertEquals(1500, first.results.stream().mapToInt(r -> r.trades().size()).sum());
        assertEquals(first.md.snapshot(), second.md.snapshot()); assertEquals(first.md.l2(), second.md.l2());
        assertEquals(first.buyer.journal(), second.buyer.journal()); assertEquals(first.seller.journal(), second.seller.journal());
        assertEquals(first.buyer.view(), ExecutionJournal.replay(first.buyer.journal()).view());
        assertEquals(first.seller.view(), ExecutionJournal.replay(first.seller.journal()).view());
        assertEquals(List.of(3001L, 3002L), first.engine.snapshot().bids().getFirst().orders().stream().map(MatchingOrder::orderId).toList());
        long bought = first.buyer.view().orders().stream().mapToLong(o -> o.cumQty()).sum();
        long sold = first.seller.view().orders().stream().mapToLong(o -> o.cumQty()).sum();
        assertEquals(36_250, bought); assertEquals(bought, sold);
    }

    private static MatchingTest.Harness replay(List<MatchingCommand> commands) {
        var h = new MatchingTest.Harness(); var reference = new ListModel();
        for (var command : commands) {
            var expectedTrades = reference.apply(command); var actual = h.apply(command);
            assertEquals(expectedTrades, actual.trades());
            assertEquals(reference.snapshot(), h.engine.snapshot());
        }
        return h;
    }

    @Test void seededMixed1500CommandsMatchIndependentLinearScanModelAfterEveryCommand() {
        var engine = new MatchingEngine("TEST"); var reference = new ListModel(); var random = new Random(2301);
        var md = new MarketDataOutputAdapter("TEST");
        for (int i = 1; i <= 1500; i++) {
            MatchingCommand command;
            if (reference.active.isEmpty() || random.nextInt(100) < 55) {
                command = n(i, random.nextBoolean() ? BUY : SELL, 95 + random.nextInt(11), 1 + random.nextInt(100));
            } else {
                var order = reference.active.get(random.nextInt(reference.active.size()));
                command = random.nextBoolean()
                        ? new MatchingCommand.CancelOrder("C" + i, order.orderId(), order.participant())
                        : new MatchingCommand.ReplaceOrder("R" + i, order.orderId(), order.participant(),
                                random.nextBoolean() ? order.priceTicks() : 95 + random.nextInt(11), order.cumQuantity() + 1 + random.nextInt(100));
            }
            var trades = reference.apply(command); var result = engine.apply(command);
            assertEquals(trades, result.trades(), "command " + i); assertEquals(reference.snapshot(), engine.snapshot(), "command " + i);
            engine.publishNext(md::onResult); engine.assertInvariants();
            assertEquals(MarketDataOutputAdapter.project(reference.snapshot()), md.snapshot());
        }
    }

    /** Deliberately slow oracle: an unsorted list, linear best-order search, immutable order values.
     * No engine levels/index/links, production matching helper or production snapshot grouping. */
    private static final class ListModel {
        final List<MatchingOrder> active = new ArrayList<>();
        long priority = 1, tradeId = 1;
        List<Trade> apply(MatchingCommand command) {
            MatchingOrder incoming;
            if (command instanceof MatchingCommand.NewOrder n) {
                incoming = new MatchingOrder(n.orderId(), n.participant(), n.requestId(), n.requestId(), n.side(),
                        n.priceTicks(), n.totalQuantity(), 0, n.totalQuantity(), priority++);
            } else {
                var old = active.stream().filter(o -> o.orderId() == command.orderId()).findFirst().orElseThrow();
                active.remove(old);
                if (command instanceof MatchingCommand.CancelOrder) return List.of();
                var r = (MatchingCommand.ReplaceOrder) command;
                boolean retains = old.priceTicks() == r.priceTicks() && r.totalQuantity() <= old.totalQuantity();
                incoming = new MatchingOrder(old.orderId(), old.participant(), old.rootRequestId(), r.requestId(), old.side(),
                        r.priceTicks(), r.totalQuantity(), old.cumQuantity(), r.totalQuantity() - old.cumQuantity(), retains ? old.priority() : priority++);
            }
            var trades = new ArrayList<Trade>();
            while (incoming.remainingQuantity() > 0) {
                MatchingOrder maker = null;
                for (var candidate : active) {
                    if (candidate.side() == incoming.side()) continue;
                    if (incoming.side() == BUY ? candidate.priceTicks() > incoming.priceTicks() : candidate.priceTicks() < incoming.priceTicks()) continue;
                    if (maker == null || (incoming.side() == BUY ? candidate.priceTicks() < maker.priceTicks() : candidate.priceTicks() > maker.priceTicks())
                            || candidate.priceTicks() == maker.priceTicks() && candidate.priority() < maker.priority()) maker = candidate;
                }
                if (maker == null) break;
                long qty = Math.min(incoming.remainingQuantity(), maker.remainingQuantity());
                trades.add(new Trade(tradeId++, maker.orderId(), incoming.orderId(), incoming.side(), qty, maker.priceTicks()));
                active.remove(maker);
                if (maker.remainingQuantity() > qty) active.add(fill(maker, qty));
                incoming = fill(incoming, qty);
            }
            if (incoming.remainingQuantity() > 0) active.add(incoming);
            return trades;
        }
        private static MatchingOrder fill(MatchingOrder o, long qty) {
            return new MatchingOrder(o.orderId(), o.participant(), o.rootRequestId(), o.clientRequestId(), o.side(),
                    o.priceTicks(), o.totalQuantity(), o.cumQuantity() + qty, o.remainingQuantity() - qty, o.priority());
        }
        MatchingEngineSnapshot snapshot() { return new MatchingEngineSnapshot("TEST", levels(BUY), levels(SELL)); }
        private List<MatchingEngineSnapshot.Level> levels(MatchingOrder.Side side) {
            var prices = active.stream().filter(o -> o.side() == side).map(MatchingOrder::priceTicks).distinct()
                    .sorted(side == BUY ? Comparator.reverseOrder() : Comparator.naturalOrder()).toList();
            var result = new ArrayList<MatchingEngineSnapshot.Level>();
            for (long price : prices) {
                var orders = active.stream().filter(o -> o.side() == side && o.priceTicks() == price)
                        .sorted(Comparator.comparingLong(MatchingOrder::priority)).toList();
                result.add(new MatchingEngineSnapshot.Level(price, orders.stream().mapToLong(MatchingOrder::remainingQuantity).sum(), orders));
            }
            return result;
        }
    }
}
