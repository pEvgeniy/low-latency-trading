package org.hft.simulation;

import org.hft.gateway.*;
import org.hft.orders.*;
import org.hft.risk.*;
import org.hft.strategy.*;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class QuoteLedgerPublicationTest {
    private record Fixture(PreTradeRiskManager risk, GatewayControl gateway, QuoteManager quotes) { }
    private Fixture fixture() {
        var budget = new RiskLimits.Budget(1000, Long.MAX_VALUE, 1000, Long.MAX_VALUE);
        var risk = new PreTradeRiskManager(new RiskLimits(budget, Map.of("A", budget), Map.of("TEST", budget),
                Long.MAX_VALUE, 0), token -> { token.verifyDispatch(); return OrderGateway.Outcome.SENT; }, () -> 0);
        risk.tradingReady(true); risk.marketData("TEST", new PreTradeRiskManager.MarketData(1_000_000, 1_000_000, 0, true));
        var gateway = new GatewayControl(risk, () -> 0, 32, 1_000_000, 1_000_000);
        var quotes = new QuoteManager("A", "TEST", risk, gateway, () -> 0, StrategyParameters.defaults());
        assertEquals(GatewayDecision.Disposition.SENT, gateway.submit(new GatewayCommand("A",
                new OrderCommand.New("first", "TEST", OwnOrder.Side.BUY, 5, BigDecimal.valueOf(100)), Long.MAX_VALUE)).disposition());
        assertTrue(quotes.onExecution(new OrderUpdate("ack", OrderUpdate.Kind.ACCEPTED, "first", "", "ME1", "TEST",
                OwnOrder.Side.BUY, 5, BigDecimal.valueOf(100), false)));
        return new Fixture(risk, gateway, quotes);
    }
    private OrderUpdate fill(String id, long qty, BigDecimal price) {
        return new OrderUpdate(id, OrderUpdate.Kind.FILL, "first", "", "ME1", "TEST", OwnOrder.Side.BUY, qty, price, false);
    }
    private int pending(QuoteManager quotes) throws ReflectiveOperationException {
        var ledgerField = QuoteManager.class.getDeclaredField("ledger"); ledgerField.setAccessible(true);
        var ledger = ledgerField.get(quotes); var field = ledger.getClass().getDeclaredField("awaitingMarkout"); field.setAccessible(true);
        return ((Collection<?>) field.get(ledger)).size();
    }

    @Test void failedRiskReportDoesNotPublishPreparedCashHistoryOrMarkouts() throws Exception {
        var f = fixture(); var good = fill("good", 2, BigDecimal.valueOf(100)); assertTrue(f.quotes.onExecution(good));
        var before = f.quotes.snapshot(); assertEquals(1, pending(f.quotes));
        assertThrows(IllegalArgumentException.class, () -> f.quotes.onExecution(fill("overfill", 4, BigDecimal.valueOf(100))));
        assertEquals(before, f.quotes.snapshot()); assertEquals(1, pending(f.quotes));
        assertEquals(2, f.risk.order("first").cumQty());
        assertTrue(f.risk.journal().stream().anyMatch(e -> e instanceof ExecutionJournal.Halt));
        assertFalse(f.quotes.onExecution(good)); assertEquals(before, f.quotes.snapshot());
    }

    @Test void duplicateAndConflictNeverAddAnotherCashOrMarkoutEntry() throws Exception {
        var f = fixture(); var event = fill("fill", 2, BigDecimal.valueOf(100)); assertTrue(f.quotes.onExecution(event));
        var before = f.quotes.snapshot(); var journal = f.risk.journal();
        assertFalse(f.quotes.onExecution(event)); assertEquals(journal, f.risk.journal());
        assertThrows(IllegalArgumentException.class, () -> f.quotes.onExecution(fill("fill", 1, BigDecimal.valueOf(100))));
        assertEquals(before, f.quotes.snapshot()); assertEquals(1, pending(f.quotes));
        assertNotEquals(GatewayStatus.State.ACTIVE, f.gateway.status().state());
    }

    @Test void ledgerArithmeticFailurePrecedesRiskAndKeepsFillIdUnpublished() throws Exception {
        var f = fixture(); var before = f.quotes.snapshot();
        assertThrows(ArithmeticException.class, () -> f.quotes.onExecution(fill("fractional", 1, new BigDecimal("100.5"))));
        assertEquals(before, f.quotes.snapshot()); assertEquals(0, pending(f.quotes)); assertEquals(0, f.risk.order("first").cumQty());
        assertFalse(f.risk.journal().stream().anyMatch(e -> e instanceof ExecutionJournal.Halt));
        assertNotEquals(GatewayStatus.State.ACTIVE, f.gateway.status().state());
    }

    @Test void recoveryCopyPublishesAtomicallyAndRecoveredFillAwaitsTheNextMarketExactlyOnce() throws Exception {
        var f = fixture(); f.gateway.onTransportDisconnected(); f.gateway.onTransportReconnected();
        long epoch = f.gateway.beginReconciliation(); var recovered = fill("recovered", 2, BigDecimal.valueOf(100));
        var wrong = new ReconciliationResult(epoch, true, List.of(new ExecutionJournal.Reconciliation("first", "first", "ME1",
                OwnOrder.Status.PARTIALLY_FILLED, 5, 3, 2, BigDecimal.valueOf(100))));
        var before = f.quotes.snapshot();
        assertFalse(f.quotes.onReconciliationCompleted(wrong, List.of(recovered)));
        assertEquals(before, f.quotes.snapshot()); assertEquals(0, pending(f.quotes)); assertEquals(0, f.risk.order("first").cumQty());
        var valid = new ReconciliationResult(epoch, true, List.of(new ExecutionJournal.Reconciliation("first", "first", "ME1",
                OwnOrder.Status.PARTIALLY_FILLED, 5, 2, 3, BigDecimal.valueOf(100))));
        assertTrue(f.quotes.onReconciliationCompleted(valid, List.of(recovered)));
        assertEquals(-400, f.quotes.snapshot().cash()); assertEquals(2, f.quotes.snapshot().position()); assertEquals(1, pending(f.quotes));
        assertTrue(f.quotes.onReconciliationCompleted(valid, List.of(recovered)));
        assertFalse(f.quotes.onExecution(recovered)); assertEquals(1, pending(f.quotes));
        f.quotes.onMarket(new MarketSnapshot("TEST", 90, 92, 0, 0, true));
        assertEquals(1, f.quotes.snapshot().negativeMarkouts()); assertEquals(0, pending(f.quotes));
        f.quotes.onMarket(new MarketSnapshot("TEST", 110, 112, 0, 0, true));
        assertFalse(f.quotes.onExecution(recovered)); assertEquals(1, f.quotes.snapshot().negativeMarkouts());
        assertEquals(1, f.quotes.snapshot().fillCount());
    }
}
