package org.hft.experiments.risk;

import org.hft.experiments.fix.OrderCommand;
import org.hft.experiments.fix.OrderUpdate;
import org.hft.experiments.fix.OwnOrder;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;

import static org.hft.experiments.risk.RiskDecision.Reason.*;
import static org.hft.experiments.risk.RiskSnapshot.*;
import static org.junit.jupiter.api.Assertions.*;

class PortfolioTest {
    private static final long PRICE = 2_505_000;
    private static RiskLimits.Budget unlimited() { return new RiskLimits.Budget(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE); }
    private static RiskLimits.Budget position(long max) { return new RiskLimits.Budget(Long.MAX_VALUE, Long.MAX_VALUE, max, Long.MAX_VALUE); }
    private static OrderCommand.New command(String id, String symbol, OwnOrder.Side side, long qty, long price) {
        return new OrderCommand.New(id, symbol, side, qty, BigDecimal.valueOf(price, 4));
    }
    private static PreTradeRiskManager manager(RiskLimits limits, Map<PositionKey, Long> seed) {
        var risk = new PreTradeRiskManager(limits, new MockOrderGateway(), () -> 1000, seed);
        limits.instruments().keySet().forEach(symbol -> risk.marketData(symbol,
                new PreTradeRiskManager.MarketData(PRICE, PRICE, 1000, true)));
        risk.tradingReady(true); return risk;
    }

    @Test void accountPositionBudgetAggregatesDistinctSymbolsWithoutShareNetting() {
        var limits = new RiskLimits(unlimited(), Map.of("A", position(100)), Map.of("X", unlimited(), "Y", unlimited()), 100, 0);
        var risk = manager(limits, Map.of());
        assertTrue(risk.reserveNew("A", command("N1", "X", OwnOrder.Side.BUY, 60, PRICE)).approved());
        var decision = risk.reserveNew("A", command("N2", "Y", OwnOrder.Side.SELL, 60, PRICE));
        assertEquals(MAX_POSITION, decision.reason()); assertEquals("account:A", decision.scope());
        assertEquals(60, risk.snapshot().accounts().get("A").grossWorstPosition());
    }

    @Test void instrumentBudgetAggregatesAccountsAndAccountBudgetRemainsIndependent() {
        var limits = new RiskLimits(unlimited(), Map.of("A", unlimited(), "B", unlimited()), Map.of("X", position(100)), 100, 0);
        var risk = manager(limits, Map.of());
        assertTrue(risk.reserveNew("A", command("N1", "X", OwnOrder.Side.BUY, 60, PRICE)).approved());
        var decision = risk.reserveNew("B", command("N2", "X", OwnOrder.Side.SELL, 60, PRICE));
        assertEquals(MAX_POSITION, decision.reason()); assertEquals("instrument:X", decision.scope());
        assertEquals(0, risk.snapshot().accounts().get("B").outstandingNotional());
    }

    @Test void initialPositionsAcrossAccountsAreNotSilentlyNettedGlobally() {
        var limits = new RiskLimits(position(100), Map.of("A", unlimited(), "B", unlimited()), Map.of("X", unlimited()), 100, 0);
        var risk = manager(limits, Map.of(new PositionKey("A", "X"), 50L, new PositionKey("B", "X"), -50L));
        assertEquals(100, risk.snapshot().global().grossWorstPosition());
        assertEquals(MAX_POSITION, risk.reserveNew("A", command("N1", "X", OwnOrder.Side.BUY, 1, PRICE)).reason());
    }

    @Test void orderAndOutstandingLimitsApplyAtTheirConfiguredScope() {
        var limits = new RiskLimits(unlimited(), Map.of("A", new RiskLimits.Budget(1000, Long.MAX_VALUE, 1000, 100 * PRICE)),
                Map.of("X", new RiskLimits.Budget(60, 60 * PRICE, 1000, Long.MAX_VALUE)), 100, 0);
        var risk = manager(limits, Map.of());
        var big = risk.reserveNew("A", command("N1", "X", OwnOrder.Side.BUY, 61, PRICE));
        assertEquals(MAX_ORDER_QTY, big.reason()); assertEquals("instrument:X", big.scope());
        assertTrue(risk.reserveNew("A", command("N1", "X", OwnOrder.Side.BUY, 60, PRICE)).approved());
        var total = risk.reserveNew("A", command("N2", "X", OwnOrder.Side.SELL, 60, PRICE));
        assertEquals(MAX_OUTSTANDING_NOTIONAL, total.reason()); assertEquals("account:A", total.scope());
    }

    @Test void sellFillsBecomeNegativePositionAndNativePartialCancelReleasesOnlyDecrement() {
        var risk = manager(new RiskLimits(unlimited(), Map.of("A", unlimited()), Map.of("X", unlimited()), 100, 0), Map.of());
        var command = command("S1", "X", OwnOrder.Side.SELL, 100, PRICE);
        var token = risk.reserveNew("A", command).reservation().orElseThrow(); risk.submit(token);
        risk.onEvent(update("ACK", OrderUpdate.Kind.ACCEPTED, 100, PRICE));
        var execution = update("FILL", OrderUpdate.Kind.FILL, 40, PRICE);
        risk.onEvent(execution); risk.onEvent(update("PARTIAL", OrderUpdate.Kind.REDUCED, 20, 0));
        assertEquals(new Exposure(-40, 0, 40, 40 * PRICE, -40, -80), risk.snapshot().positions().get(new PositionKey("A", "X")));
        assertFalse(risk.onEvent(execution));
        risk.onEvent(update("CANCEL", OrderUpdate.Kind.REDUCED, 40, 0));
        assertEquals(new Exposure(-40, 0, 0, 0, -40, -40), risk.snapshot().positions().get(new PositionKey("A", "X")));
    }

    @Test void multiplyOverflowAndUnrepresentablePricesNeverPublishReservation() {
        var limits = new RiskLimits(unlimited(), Map.of("A", unlimited()), Map.of("X", unlimited()), 100, 0);
        var risk = manager(limits, Map.of());
        var before = risk.snapshot();
        assertEquals(ARITHMETIC_OVERFLOW, risk.reserveNew("A", command("N1", "X", OwnOrder.Side.BUY, Long.MAX_VALUE, PRICE)).reason());
        assertEquals(before, risk.snapshot());
        var fractional = new OrderCommand.New("N1", "X", OwnOrder.Side.BUY, 1, new BigDecimal("250.50001"));
        assertFalse(risk.reserveNew("A", fractional).approved());
        assertEquals(before, risk.snapshot());
    }

    @Test void additionOverflowAcrossOtherwiseValidReservationsIsRejectedAtomically() {
        var limits = new RiskLimits(unlimited(), Map.of("A", unlimited()), Map.of("X", unlimited()), 100, 0);
        var risk = manager(limits, Map.of());
        risk.marketData("X", new PreTradeRiskManager.MarketData(1, 1, 1000, true));
        long quantity = Long.MAX_VALUE / 2 + 1;
        assertTrue(risk.reserveNew("A", command("N1", "X", OwnOrder.Side.BUY, quantity, 1)).approved());
        var before = risk.snapshot();
        assertEquals(ARITHMETIC_OVERFLOW, risk.reserveNew("A", command("N2", "X", OwnOrder.Side.SELL, quantity, 1)).reason());
        assertEquals(before, risk.snapshot());
    }

    @Test void seedAndMarketDataOverflowFailBeforeStateMutation() {
        var limits = new RiskLimits(unlimited(), Map.of("A", unlimited()), Map.of("X", unlimited()), 100, 1);
        assertThrows(ArithmeticException.class, () -> manager(limits, Map.of(new PositionKey("A", "X"), Long.MIN_VALUE)));
        var risk = manager(limits, Map.of()); var before = risk.snapshot();
        assertThrows(ArithmeticException.class, () -> risk.marketData("X", new PreTradeRiskManager.MarketData(Long.MAX_VALUE, Long.MAX_VALUE, 1000, true)));
        assertEquals(before, risk.snapshot());
        assertTrue(risk.reserveNew("A", command("N1", "X", OwnOrder.Side.BUY, 1, PRICE)).approved());
    }

    @Test void snapshotsAndJournalAreDetachedImmutableValues() {
        var risk = manager(new RiskLimits(unlimited(), Map.of("A", unlimited()), Map.of("X", unlimited()), 100, 0), Map.of());
        var before = risk.snapshot(); var journal = risk.journal();
        risk.reserveNew("A", command("N1", "X", OwnOrder.Side.BUY, 1, PRICE));
        assertTrue(before.positions().isEmpty()); assertTrue(journal.isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> risk.snapshot().positions().clear());
        assertThrows(UnsupportedOperationException.class, () -> risk.journal().clear());
    }

    private static OrderUpdate update(String id, OrderUpdate.Kind kind, long quantity, long price) {
        return new OrderUpdate(id, kind, "S1", "", "1001", "X", OwnOrder.Side.SELL, quantity, BigDecimal.valueOf(price, 4), false);
    }
}
