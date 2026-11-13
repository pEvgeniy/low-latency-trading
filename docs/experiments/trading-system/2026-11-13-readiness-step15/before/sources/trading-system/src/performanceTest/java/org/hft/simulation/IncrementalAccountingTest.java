package org.hft.simulation;

import org.hft.orders.*;
import org.hft.risk.*;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class IncrementalAccountingTest {
    private PreTradeRiskManager risk(long limit, BigDecimal price) {
        var budget = new RiskLimits.Budget(limit, Long.MAX_VALUE, limit, Long.MAX_VALUE);
        var risk = new PreTradeRiskManager(new RiskLimits(budget, Map.of("A", budget, "B", budget),
                Map.of("X", budget, "Y", budget), Long.MAX_VALUE, 1_000_000),
                token -> { token.verifyDispatch(); return OrderGateway.Outcome.SENT; }, () -> 0);
        risk.tradingReady(true);
        long units = price.movePointRight(4).longValueExact();
        risk.marketData("X", new PreTradeRiskManager.MarketData(units, units, 0, true));
        risk.marketData("Y", new PreTradeRiskManager.MarketData(units, units, 0, true));
        return risk;
    }

    private void submit(PreTradeRiskManager risk, RiskDecision decision) {
        assertTrue(decision.approved(), decision.toString());
        assertEquals(OrderGateway.Outcome.SENT, risk.submit(decision.reservation().orElseThrow()));
    }

    private OrderUpdate update(String event, OrderUpdate.Kind kind, String client, String original, String exchange,
                               String symbol, OwnOrder.Side side, long quantity, BigDecimal price) {
        return new OrderUpdate(event, kind, client, original, exchange, symbol, side, quantity, price, false);
    }

    private void newWorking(PreTradeRiskManager risk, String id, OwnOrder.Side side, long quantity, BigDecimal price) {
        submit(risk, risk.reserveNew("A", new OrderCommand.New(id, "X", side, quantity, price)));
        risk.onEvent(update("ack-" + id, OrderUpdate.Kind.ACCEPTED, id, "", "ME-" + id, "X", side, quantity, price));
    }

    /** Independent BigInteger reconstruction for New/accepted/fill stream; no pending Replace in this model. */
    private void reference(PreTradeRiskManager risk, Map<String, String> accountsByRoot) {
        var cells = new HashMap<RiskSnapshot.PositionKey, BigInteger[]>();
        var expectedOrders = new HashMap<String, RiskSnapshot.OrderExposure>();
        for (var order : risk.orders()) {
            assertFalse(order.pending().filter(p -> p.action() == OwnOrder.Action.REPLACE).isPresent());
            var key = new RiskSnapshot.PositionKey(accountsByRoot.get(order.rootId()), order.symbol());
            var cell = cells.computeIfAbsent(key, ignored -> new BigInteger[]{BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO});
            var cum = BigInteger.valueOf(order.cumQty());
            cell[0] = cell[0].add(order.side() == OwnOrder.Side.BUY ? cum : cum.negate());
            int index = order.side() == OwnOrder.Side.BUY ? 1 : 2;
            cell[index] = cell[index].add(BigInteger.valueOf(order.leavesQty()));
            var notional = BigInteger.valueOf(order.leavesQty()).multiply(order.price().movePointRight(4).toBigIntegerExact());
            cell[3] = cell[3].add(notional);
            expectedOrders.put(order.rootId(), new RiskSnapshot.OrderExposure(order.leavesQty(), notional.longValueExact()));
        }
        var snapshot = risk.snapshot();
        assertEquals(expectedOrders, snapshot.orders()); assertEquals(cells.size(), snapshot.positions().size());
        var accountTotals = new HashMap<String, BigInteger[]>(); var instrumentTotals = new HashMap<String, BigInteger[]>();
        for (String account : List.of("A", "B")) accountTotals.put(account, new BigInteger[]{BigInteger.ZERO, BigInteger.ZERO});
        for (String symbol : List.of("X", "Y")) instrumentTotals.put(symbol, new BigInteger[]{BigInteger.ZERO, BigInteger.ZERO});
        BigInteger gross = BigInteger.ZERO, notional = BigInteger.ZERO;
        for (var entry : cells.entrySet()) {
            var c = entry.getValue(); var key = entry.getKey();
            var high = c[0].add(c[1]); var low = c[0].subtract(c[2]);
            var worst = high.abs().max(low.abs());
            assertEquals(new RiskSnapshot.Exposure(c[0].longValueExact(), c[1].longValueExact(), c[2].longValueExact(),
                    c[3].longValueExact(), high.longValueExact(), low.longValueExact()), snapshot.positions().get(key));
            gross = gross.add(worst); notional = notional.add(c[3]);
            for (var total : List.of(accountTotals.get(key.account()), instrumentTotals.get(key.symbol()))) {
                total[0] = total[0].add(worst); total[1] = total[1].add(c[3]);
            }
        }
        assertEquals(new RiskSnapshot.Scope(gross.longValueExact(), notional.longValueExact()), snapshot.global());
        accountTotals.forEach((key, value) -> assertEquals(new RiskSnapshot.Scope(value[0].longValueExact(), value[1].longValueExact()), snapshot.accounts().get(key)));
        instrumentTotals.forEach((key, value) -> assertEquals(new RiskSnapshot.Scope(value[0].longValueExact(), value[1].longValueExact()), snapshot.instruments().get(key)));
    }

    @Test void multiAccountAndSymbolStreamMatchesBigIntegerReferenceAndRetainsSnapshots() {
        var price = BigDecimal.valueOf(100); var risk = risk(10000, price);
        var bindings = new HashMap<String, String>(); RiskSnapshot retained = null;
        for (int i = 0; i < 80; i++) {
            String id = "R" + i, account = (i & 1) == 0 ? "A" : "B", symbol = (i & 2) == 0 ? "X" : "Y";
            var side = (i & 4) == 0 ? OwnOrder.Side.BUY : OwnOrder.Side.SELL;
            submit(risk, risk.reserveNew(account, new OrderCommand.New(id, symbol, side, 3, price)));
            bindings.put(id, account); reference(risk, bindings);
            risk.onEvent(update("ack-" + i, OrderUpdate.Kind.ACCEPTED, id, "", "ME-" + i, symbol, side, 3, price));
            reference(risk, bindings);
            risk.onEvent(update("partial-" + i, OrderUpdate.Kind.FILL, id, "", "ME-" + i, symbol, side, 1, price));
            reference(risk, bindings); if (i == 0) retained = risk.snapshot();
            risk.onEvent(update("done-" + i, OrderUpdate.Kind.FILL, id, "", "ME-" + i, symbol, side, 2, price));
            reference(risk, bindings);
        }
        assertNotNull(retained);
        assertEquals(1, retained.positions().get(new RiskSnapshot.PositionKey("A", "X")).position());
        assertEquals(2, retained.orders().get("R0").reservedQty());
        assertEquals(3, retained.accounts().get("A").grossWorstPosition());
        assertEquals(1, retained.orders().size());
    }

    private void exposure(PreTradeRiskManager risk, long position, long buys, long notional) {
        var cell = risk.positionExposure("A", "X");
        assertEquals(new RiskSnapshot.Exposure(position, buys, 0, notional, position + buys, position), cell);
        assertEquals(new RiskSnapshot.Scope(position + buys, notional), risk.snapshot().global());
        assertEquals(new RiskSnapshot.OrderExposure(buys, notional), risk.snapshot().orders().get("first"));
    }

    @Test void pendingReplaceRejectFillRaceAndReductionUpdateOnlyTheirLiabilities() {
        var p = BigDecimal.valueOf(100); var next = BigDecimal.valueOf(101); var risk = risk(1000, p);
        newWorking(risk, "first", OwnOrder.Side.BUY, 10, p);
        risk.onEvent(update("fill-3", OrderUpdate.Kind.FILL, "first", "", "ME-first", "X", OwnOrder.Side.BUY, 3, p));
        exposure(risk, 3, 7, 7_000_000);
        submit(risk, risk.reserveReplace(new OrderCommand.Replace("replace-1", "first", 12, next)));
        exposure(risk, 3, 9, 9_090_000);
        risk.onEvent(new OrderReport.CancelReject("ME-first", "replace-1", "first", OrderReport.OrdStatus.PARTIALLY_FILLED, OwnOrder.Action.REPLACE, 0));
        exposure(risk, 3, 7, 7_000_000);
        submit(risk, risk.reserveReplace(new OrderCommand.Replace("replace-2", "first", 12, next)));
        risk.onEvent(update("fill-race", OrderUpdate.Kind.FILL, "first", "", "ME-first", "X", OwnOrder.Side.BUY, 1, p));
        exposure(risk, 4, 8, 8_080_000);
        risk.onEvent(update("replaced", OrderUpdate.Kind.REPLACED, "replace-2", "first", "ME-first", "X", OwnOrder.Side.BUY, 8, next));
        exposure(risk, 4, 8, 8_080_000);
        submit(risk, risk.reserveCancel(new OrderCommand.Cancel("cancel", "first")));
        risk.onEvent(update("reduced", OrderUpdate.Kind.REDUCED, "replace-2", "", "ME-first", "X", OwnOrder.Side.BUY, 3, next));
        exposure(risk, 4, 5, 5_050_000);
        risk.onEvent(update("finish", OrderUpdate.Kind.FILL, "replace-2", "", "ME-first", "X", OwnOrder.Side.BUY, 5, next));
        exposure(risk, 9, 0, 0);
    }

    @Test void nearLongBoundaryPreservesFullCalculationPrefixOverflowAndAtomicity() {
        var p = new BigDecimal("0.0001"); var risk = risk(Long.MAX_VALUE, p); long almost = Long.MAX_VALUE - 2;
        newWorking(risk, "first", OwnOrder.Side.BUY, Long.MAX_VALUE - 1, p);
        risk.onEvent(update("big-buy", OrderUpdate.Kind.FILL, "first", "", "ME-first", "X", OwnOrder.Side.BUY, almost, p));
        newWorking(risk, "second", OwnOrder.Side.BUY, 1, p);
        newWorking(risk, "hedge", OwnOrder.Side.SELL, almost, p);
        risk.onEvent(update("hedge-fill", OrderUpdate.Kind.FILL, "hedge", "", "ME-hedge", "X", OwnOrder.Side.SELL, almost, p));
        submit(risk, risk.reserveReplace(new OrderCommand.Replace("replace", "first", Long.MAX_VALUE, p)));
        risk.onEvent(update("replaced", OrderUpdate.Kind.REPLACED, "replace", "first", "ME-first", "X", OwnOrder.Side.BUY, 2, p));
        risk.onEvent(update("small-buy", OrderUpdate.Kind.FILL, "second", "", "ME-second", "X", OwnOrder.Side.BUY, 1, p));
        var before = risk.snapshot(); var journal = risk.journal();
        assertEquals(1, risk.positionExposure("A", "X").position());
        var rejected = update("prefix-overflow", OrderUpdate.Kind.FILL, "replace", "", "ME-first", "X", OwnOrder.Side.BUY, 2, p);
        // Final net position would be 3, but old insertion-order accumulation overflows at MAX_VALUE + 1.
        assertThrows(ArithmeticException.class, () -> risk.onEvent(rejected));
        assertEquals(almost, risk.order("first").cumQty());
        assertEquals(before.positions(), risk.snapshot().positions()); assertEquals(before.global(), risk.snapshot().global());
        assertEquals(before.orders(), risk.snapshot().orders()); assertEquals(before.reservations(), risk.snapshot().reservations());
        assertEquals(journal, risk.journal().subList(0, journal.size()));
        assertInstanceOf(ExecutionJournal.Halt.class, risk.journal().getLast());
        assertFalse(risk.journal().contains(rejected)); assertTrue(risk.reconciliationRequired());
    }
}
