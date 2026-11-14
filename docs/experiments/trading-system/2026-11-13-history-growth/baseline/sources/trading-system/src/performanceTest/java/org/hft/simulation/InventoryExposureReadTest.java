package org.hft.simulation;

import org.hft.gateway.*;
import org.hft.orders.*;
import org.hft.risk.*;
import org.hft.strategy.*;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class InventoryExposureReadTest {
    record Fixture(PreTradeRiskManager risk, GatewayControl gateway, QuoteManager quotes, AtomicInteger sends) { }
    private Fixture fixture() {
        var sent = new AtomicInteger();
        var budget = new RiskLimits.Budget(100, Long.MAX_VALUE, 100, Long.MAX_VALUE);
        var risk = new PreTradeRiskManager(new RiskLimits(budget, Map.of("A", budget), Map.of("TEST", budget),
                Long.MAX_VALUE, 10_000_000), token -> {
                    token.verifyDispatch(); sent.incrementAndGet(); return OrderGateway.Outcome.SENT;
                }, () -> 0);
        risk.tradingReady(true);
        risk.marketData("TEST", new PreTradeRiskManager.MarketData(99_900_000, 100_100_000, 0, true));
        var gateway = new GatewayControl(risk, () -> 0, 8, 100, 100);
        return new Fixture(risk, gateway, new QuoteManager("A", "TEST", risk, gateway, () -> 0, StrategyParameters.defaults()), sent);
    }

    private void assertReadOnly(Fixture f) {
        var before = f.risk.snapshot(); var orders = f.risk.orders(); var journal = f.risk.journal();
        int sent = f.sends.get(), queued = f.gateway.queuedCommandCount();
        for (int i = 0; i < 10; i++) {
            assertEquals(before.positions().get(new RiskSnapshot.PositionKey("A", "TEST")), f.risk.positionExposure("A", "TEST"));
            assertNull(f.risk.positionExposure("unknown", "TEST"));
            assertNull(f.risk.positionExposure("A", "unknown"));
            f.quotes.inventory();
        }
        assertEquals(before, f.risk.snapshot()); assertEquals(orders, f.risk.orders()); assertEquals(journal, f.risk.journal());
        assertEquals(sent, f.sends.get()); assertEquals(queued, f.gateway.queuedCommandCount());
    }

    @Test void absentCellPreservesZeroInventoryWithoutMutatingRisk() {
        var f = fixture(); assertNull(f.risk.positionExposure("A", "TEST"));
        assertEquals(new InventorySnapshot(0, 0, 0, 0, 0), f.quotes.inventory());
        assertReadOnly(f);
    }

    @Test void lifecycleReadsMatchSnapshotAndPreviousExposureRemainsImmutable() {
        var f = fixture();
        assertEquals(GatewayDecision.Disposition.SENT, f.gateway.submit(new GatewayCommand("A",
                new OrderCommand.New("first", "TEST", OwnOrder.Side.BUY, 2, BigDecimal.valueOf(10000)), 100)).disposition());
        var reserved = f.risk.positionExposure("A", "TEST");
        assertEquals(0, reserved.position()); assertEquals(2, reserved.outstandingBuyQty());
        assertReadOnly(f);
        f.quotes.onExecution(new OrderUpdate("ack", OrderUpdate.Kind.ACCEPTED, "first", "", "ME1", "TEST",
                OwnOrder.Side.BUY, 2, BigDecimal.valueOf(10000), false));
        f.quotes.onExecution(new OrderUpdate("fill-1", OrderUpdate.Kind.FILL, "first", "", "ME1", "TEST",
                OwnOrder.Side.BUY, 1, BigDecimal.valueOf(10000), false));
        assertEquals(new InventorySnapshot(1, 1, 0, 0, 0), f.quotes.inventory()); assertReadOnly(f);
        f.quotes.onExecution(new OrderUpdate("fill-2", OrderUpdate.Kind.FILL, "first", "", "ME1", "TEST",
                OwnOrder.Side.BUY, 1, BigDecimal.valueOf(10000), false));
        assertEquals(new InventorySnapshot(2, 0, 0, 0, 0), f.quotes.inventory()); assertReadOnly(f);
        assertEquals(0, reserved.position()); assertEquals(2, reserved.outstandingBuyQty());
        assertEquals(1, f.sends.get());
    }

    @Test void queryDoesNotReconcileOrReenableTradingAfterHalt() {
        var f = fixture();
        f.gateway.onEvent(new ExecutionJournal.Halt("protocol"));
        assertTrue(f.risk.reconciliationRequired()); assertFalse(f.gateway.status().tradingReady());
        assertReadOnly(f);
        assertTrue(f.risk.reconciliationRequired()); assertFalse(f.gateway.status().tradingReady());
    }
}
