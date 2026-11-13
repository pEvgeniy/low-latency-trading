package org.hft.simulation;

import org.hft.orders.*;
import org.hft.risk.*;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

class IncrementalNewAccountingTest {
    private final RiskLimits.Budget generous = new RiskLimits.Budget(Long.MAX_VALUE, Long.MAX_VALUE,
            Long.MAX_VALUE, Long.MAX_VALUE);

    private PreTradeRiskManager risk(RiskLimits.Budget global, Map<String, RiskLimits.Budget> accounts,
                                     Map<String, RiskLimits.Budget> instruments) {
        var risk = new PreTradeRiskManager(new RiskLimits(global, accounts, instruments, Long.MAX_VALUE, 0),
                token -> { token.verifyDispatch(); return OrderGateway.Outcome.SENT; }, () -> 0);
        risk.tradingReady(true);
        for (String symbol : instruments.keySet())
            risk.marketData(symbol, new PreTradeRiskManager.MarketData(1, Long.MAX_VALUE, 0, true));
        return risk;
    }

    private RiskReservation reserve(PreTradeRiskManager risk, String account, String id, String symbol,
                                    OwnOrder.Side side, long qty, BigDecimal price) {
        var result = risk.reserveNew(account, new OrderCommand.New(id, symbol, side, qty, price));
        assertTrue(result.approved(), result.toString());
        return result.reservation().orElseThrow();
    }

    /** Independent full BigInteger model includes pending Replace maxima and all account/symbol cells. */
    private void reference(PreTradeRiskManager risk, Map<String, String> bindings) {
        var snapshot = risk.snapshot();
        var cells = new HashMap<RiskSnapshot.PositionKey, BigInteger[]>();
        var orders = new HashMap<String, RiskSnapshot.OrderExposure>();
        for (var order : risk.orders()) {
            long leaves = order.leavesQty();
            var notional = BigInteger.valueOf(leaves).multiply(order.price().movePointRight(4).toBigIntegerExact());
            if (order.pending().filter(p -> p.action() == OwnOrder.Action.REPLACE).isPresent()) {
                var pending = order.pending().orElseThrow();
                long proposed = Math.max(0, pending.quantity() - order.cumQty());
                leaves = Math.max(leaves, proposed);
                notional = notional.max(BigInteger.valueOf(proposed).multiply(pending.price().movePointRight(4).toBigIntegerExact()));
            }
            orders.put(order.rootId(), new RiskSnapshot.OrderExposure(leaves, notional.longValueExact()));
            var key = new RiskSnapshot.PositionKey(bindings.get(order.rootId()), order.symbol());
            var c = cells.computeIfAbsent(key, ignored -> new BigInteger[]{BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO});
            var cum = BigInteger.valueOf(order.cumQty());
            c[0] = c[0].add(order.side() == OwnOrder.Side.BUY ? cum : cum.negate());
            int side = order.side() == OwnOrder.Side.BUY ? 1 : 2;
            c[side] = c[side].add(BigInteger.valueOf(leaves));
            c[3] = c[3].add(notional);
        }
        var expectedCells = new HashMap<RiskSnapshot.PositionKey, RiskSnapshot.Exposure>();
        var accounts = new HashMap<String, RiskSnapshot.Scope>();
        var instruments = new HashMap<String, RiskSnapshot.Scope>();
        snapshot.accounts().keySet().forEach(k -> accounts.put(k, new RiskSnapshot.Scope(0, 0)));
        snapshot.instruments().keySet().forEach(k -> instruments.put(k, new RiskSnapshot.Scope(0, 0)));
        BigInteger gross = BigInteger.ZERO, notional = BigInteger.ZERO;
        for (var entry : cells.entrySet()) {
            var key = entry.getKey(); var c = entry.getValue();
            var high = c[0].add(c[1]); var low = c[0].subtract(c[2]);
            long worst = high.abs().max(low.abs()).longValueExact();
            long money = c[3].longValueExact();
            expectedCells.put(key, new RiskSnapshot.Exposure(c[0].longValueExact(), c[1].longValueExact(),
                    c[2].longValueExact(), money, high.longValueExact(), low.longValueExact()));
            gross = gross.add(BigInteger.valueOf(worst)); notional = notional.add(c[3]);
            accounts.compute(key.account(), (k, v) -> sum(v, worst, money));
            instruments.compute(key.symbol(), (k, v) -> sum(v, worst, money));
        }
        assertEquals(expectedCells, snapshot.positions()); assertEquals(orders, snapshot.orders());
        assertEquals(new RiskSnapshot.Scope(gross.longValueExact(), notional.longValueExact()), snapshot.global());
        assertEquals(accounts, snapshot.accounts()); assertEquals(instruments, snapshot.instruments());
    }

    private RiskSnapshot.Scope sum(RiskSnapshot.Scope scope, long worst, long money) {
        return new RiskSnapshot.Scope(BigInteger.valueOf(scope.grossWorstPosition()).add(BigInteger.valueOf(worst)).longValueExact(),
                BigInteger.valueOf(scope.outstandingNotional()).add(BigInteger.valueOf(money)).longValueExact());
    }

    @Test void newReservationsAmongPendingReplaceFillsAndUnsentOrdersMatchFullReference() {
        var risk = risk(generous, Map.of("A", generous, "B", generous), Map.of("X", generous, "Y", generous));
        var bindings = new HashMap<String, String>(); var unsent = new ArrayList<RiskReservation>();
        RiskSnapshot retained = null;
        for (int i = 0; i < 80; i++) {
            String id = "N" + i, account = (i & 1) == 0 ? "A" : "B", symbol = (i & 2) == 0 ? "X" : "Y";
            var side = (i & 4) == 0 ? OwnOrder.Side.BUY : OwnOrder.Side.SELL;
            var price = BigDecimal.valueOf(100 + i);
            var token = reserve(risk, account, id, symbol, side, 5, price);
            bindings.put(id, account); reference(risk, bindings);
            if (i == 0) retained = risk.snapshot();
            if (i % 3 == 0) { unsent.add(token); continue; }
            risk.submit(token);
            risk.onEvent(new OrderUpdate("ack-" + id, OrderUpdate.Kind.ACCEPTED, id, "", "ME-" + id,
                    symbol, side, 5, price, false));
            risk.onEvent(new OrderUpdate("fill-" + id, OrderUpdate.Kind.FILL, id, "", "ME-" + id,
                    symbol, side, 2, price, false));
            if (i % 3 == 2) {
                var replace = risk.reserveReplace(new OrderCommand.Replace("replace-" + id, id, 8, price.add(BigDecimal.ONE)));
                risk.submit(replace.reservation().orElseThrow());
            }
            reference(risk, bindings);
        }
        for (var token : unsent) { risk.releaseIfSafe(token); reference(risk, bindings); }
        assertNotNull(retained); assertEquals(1, retained.orders().size());
        assertEquals(new RiskSnapshot.Scope(5, 5_000_000), retained.global());
        assertEquals(new RiskSnapshot.OrderExposure(5, 5_000_000), retained.orders().get("N0"));
        assertEquals(risk.orders(), ExecutionJournal.replay(risk.journal()).view().orders());
    }

    @Test void everyPortfolioScopeUsesPreparedTotalsAndRejectsWithoutPublishing() {
        for (boolean newCell : List.of(false, true)) for (String scope : List.of("global", "account:A", "instrument:X")) {
            for (var reason : List.of(RiskDecision.Reason.MAX_POSITION, RiskDecision.Reason.MAX_OUTSTANDING_NOTIONAL)) {
                var tight = new RiskLimits.Budget(100, Long.MAX_VALUE,
                        reason == RiskDecision.Reason.MAX_POSITION ? 5 : Long.MAX_VALUE,
                        reason == RiskDecision.Reason.MAX_OUTSTANDING_NOTIONAL ? 50_000 : Long.MAX_VALUE);
                var risk = risk(scope.equals("global") ? tight : generous,
                        Map.of("A", scope.equals("account:A") ? tight : generous, "B", generous),
                        Map.of("X", scope.equals("instrument:X") ? tight : generous, "Y", generous));
                var first = reserve(risk, "A", "first", "X", OwnOrder.Side.BUY, 3, BigDecimal.ONE);
                var before = risk.snapshot(); var orders = risk.orders(); var journal = risk.journal();
                String account = newCell && !scope.equals("account:A") ? "B" : "A";
                String symbol = newCell && !scope.equals("instrument:X") ? "Y" : "X";
                var command = new OrderCommand.New("second", symbol, OwnOrder.Side.BUY, 3, BigDecimal.ONE);
                var rejected = risk.reserveNew(account, command);
                assertEquals(reason, rejected.reason()); assertEquals(scope, rejected.scope());
                assertEquals(before, risk.snapshot()); assertEquals(orders, risk.orders()); assertEquals(journal, risk.journal());
                risk.releaseIfSafe(first);
                assertTrue(risk.reserveNew(account, command).approved());
                assertEquals(new RiskSnapshot.Scope(3, 30_000), risk.snapshot().global());
            }
        }
    }

    @Test void longBoundaryRejectsCellAndCrossCellOverflowWithoutMutation() {
        for (var side : OwnOrder.Side.values()) for (String symbol : List.of("X", "Y")) {
            var risk = risk(generous, Map.of("A", generous), Map.of("X", generous, "Y", generous));
            var price = new BigDecimal("0.0001");
            reserve(risk, "A", "huge", "X", side, Long.MAX_VALUE - 2, price);
            reserve(risk, "A", "exact", symbol, side, 2, price);
            assertEquals(Long.MAX_VALUE, risk.snapshot().global().grossWorstPosition());
            var before = risk.snapshot(); var orders = risk.orders(); var journal = risk.journal();
            var result = risk.reserveNew("A", new OrderCommand.New("overflow", symbol, side, 1, price));
            assertEquals(RiskDecision.Reason.ARITHMETIC_OVERFLOW, result.reason());
            assertEquals(before, risk.snapshot()); assertEquals(orders, risk.orders()); assertEquals(journal, risk.journal());
        }
    }

    @Test void sharedBudgetAllowsOnlyOneConcurrentNewPublication() throws Exception {
        var tight = new RiskLimits.Budget(10, Long.MAX_VALUE, 1, Long.MAX_VALUE);
        var risk = risk(tight, Map.of("A", generous), Map.of("X", generous));
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var futures = new ArrayList<Future<RiskDecision>>();
            for (int i = 0; i < 2; i++) {
                String id = "concurrent-" + i;
                futures.add(executor.submit(() -> {
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    return risk.reserveNew("A", new OrderCommand.New(id, "X", OwnOrder.Side.BUY, 1, BigDecimal.ONE));
                }));
            }
            start.countDown(); int approved = 0;
            for (var future : futures) {
                var result = future.get(5, TimeUnit.SECONDS);
                if (result.approved()) approved++;
                else { assertEquals(RiskDecision.Reason.MAX_POSITION, result.reason()); assertEquals("global", result.scope()); }
            }
            assertEquals(1, approved); assertEquals(1, risk.orders().size()); assertEquals(1, risk.journal().size());
            assertEquals(1, risk.snapshot().reservations().size());
            assertEquals(1, risk.snapshot().global().grossWorstPosition());
        }
    }
}
