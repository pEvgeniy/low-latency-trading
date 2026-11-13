package org.hft.simulation;

import org.hft.gateway.GatewayCommand;
import org.hft.gateway.GatewayControl;
import org.hft.gateway.GatewayDecision;
import org.hft.orders.OrderCommand;
import org.hft.orders.OrderUpdate;
import org.hft.orders.OwnOrder;
import org.hft.risk.OrderGateway;
import org.hft.risk.PreTradeRiskManager;
import org.hft.risk.RiskLimits;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RiskGateObservationTest {
    @Test void killSwitchObservationPreservesAdmissionAndCancelPolicy() {
        var sends = new AtomicInteger();
        var budget = new RiskLimits.Budget(100, Long.MAX_VALUE, 100, Long.MAX_VALUE);
        var risk = new PreTradeRiskManager(new RiskLimits(budget, Map.of("A", budget), Map.of("TEST", budget),
                Long.MAX_VALUE, 10_000_000), token -> {
                    token.verifyDispatch(); sends.incrementAndGet(); return OrderGateway.Outcome.SENT;
                }, () -> 0);
        risk.tradingReady(true);
        risk.marketData("TEST", new PreTradeRiskManager.MarketData(99_900_000, 100_100_000, 0, true));
        var gateway = new GatewayControl(risk, () -> 0, 8, 10, 10);
        assertFalse(risk.killSwitch());
        assertEquals(GatewayDecision.Disposition.SENT, gateway.submit(new GatewayCommand("A",
                new OrderCommand.New("first", "TEST", OwnOrder.Side.BUY, 1, BigDecimal.valueOf(10000)), 100)).disposition());
        gateway.onEvent(new OrderUpdate("ack", OrderUpdate.Kind.ACCEPTED, "first", "", "ME1", "TEST",
                OwnOrder.Side.BUY, 1, BigDecimal.valueOf(10000), false));
        risk.killSwitch(true); // Keep gateway ACTIVE to exercise the risk flag, not its local state gate.
        var before = risk.snapshot();
        var journal = risk.journal();
        for (int i = 0; i < 10; i++) assertEquals(before.killSwitch(), risk.killSwitch());
        assertEquals(before, risk.snapshot());
        assertEquals(journal, risk.journal());
        var blocked = gateway.submit(new GatewayCommand("A",
                new OrderCommand.New("blocked", "TEST", OwnOrder.Side.BUY, 1, BigDecimal.valueOf(10000)), 100));
        assertEquals(GatewayDecision.Disposition.REJECTED, blocked.disposition());
        assertEquals(GatewayDecision.Reason.HALTED, blocked.reason());
        assertEquals(1, sends.get());
        assertEquals(before, risk.snapshot());
        assertEquals(GatewayDecision.Disposition.SENT, gateway.submit(new GatewayCommand("A",
                new OrderCommand.Cancel("cancel", "first"), 100)).disposition());
        assertEquals(2, sends.get()); // Risk-reducing cancel remains available while kill switch is set.
        risk.killSwitch(false);
        assertFalse(risk.killSwitch());
        assertEquals(risk.snapshot().killSwitch(), risk.killSwitch());
        assertEquals(GatewayDecision.Disposition.SENT, gateway.submit(new GatewayCommand("A",
                new OrderCommand.New("after-reset", "TEST", OwnOrder.Side.BUY, 1, BigDecimal.valueOf(10000)), 100)).disposition());
        assertEquals(3, sends.get());
    }
}
