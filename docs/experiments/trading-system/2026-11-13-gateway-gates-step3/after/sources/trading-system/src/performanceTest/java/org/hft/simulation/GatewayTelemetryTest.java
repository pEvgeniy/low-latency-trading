package org.hft.simulation;

import org.hft.gateway.*;
import org.hft.orders.*;
import org.hft.risk.*;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class GatewayTelemetryTest {
    @Test void scalarReadsMatchStatusWithoutDispatchingOrExpiringOrdinaryAndUrgentQueues() {
        long[] now = {0};
        var sends = new AtomicInteger();
        var budget = new RiskLimits.Budget(100, Long.MAX_VALUE, 100, Long.MAX_VALUE);
        var risk = new PreTradeRiskManager(new RiskLimits(budget, Map.of("A", budget), Map.of("TEST", budget),
                Long.MAX_VALUE, 10_000_000), token -> {
                    token.verifyDispatch(); sends.incrementAndGet(); return OrderGateway.Outcome.SENT;
                }, () -> now[0]);
        risk.tradingReady(true);
        risk.marketData("TEST", new PreTradeRiskManager.MarketData(99_900_000, 100_100_000, 0, true));
        var gateway = new GatewayControl(risk, () -> now[0], 8, 1, 1);
        assertEquals(0, gateway.queuedCommandCount()); assertEquals(1, gateway.availableTokens());
        assertEquals(GatewayDecision.Disposition.SENT, gateway.submit(new GatewayCommand("A",
                new OrderCommand.New("first", "TEST", OwnOrder.Side.BUY, 1, BigDecimal.valueOf(10000)), 100)).disposition());
        gateway.onEvent(new OrderUpdate("ack-first", OrderUpdate.Kind.ACCEPTED, "first", "", "ME1", "TEST",
                OwnOrder.Side.BUY, 1, BigDecimal.valueOf(10000), false));
        assertEquals(GatewayDecision.Disposition.QUEUED, gateway.submit(new GatewayCommand("A",
                new OrderCommand.New("ordinary", "TEST", OwnOrder.Side.BUY, 1, BigDecimal.valueOf(10000)), 100)).disposition());
        assertEquals(GatewayDecision.Disposition.QUEUED, gateway.submit(new GatewayCommand("A",
                new OrderCommand.Cancel("urgent", "first"), 100)).disposition());
        var before = risk.snapshot(); var journal = risk.journal();
        now[0] = 200; // Both queued commands have expired; observation must not process them.
        for (int i = 0; i < 10; i++) {
            assertEquals(2, gateway.queuedCommandCount()); assertEquals(0, gateway.availableTokens());
            assertEquals(gateway.status().queued(), gateway.queuedCommandCount());
            assertEquals(gateway.status().availableTokens(), gateway.availableTokens());
        }
        assertEquals(1, sends.get()); assertEquals(before, risk.snapshot()); assertEquals(journal, risk.journal());
        gateway.drain();
        assertEquals(0, gateway.queuedCommandCount()); assertEquals(1, sends.get());
        assertEquals(RiskReservation.State.NOT_SENT, risk.snapshot().reservations().get("ordinary"));
        assertEquals(RiskReservation.State.NOT_SENT, risk.snapshot().reservations().get("urgent"));
        now[0] = 1_000_000_000L;
        assertEquals(1, gateway.availableTokens()); assertEquals(gateway.status().availableTokens(), gateway.availableTokens());
        assertEquals(0, gateway.queuedCommandCount()); assertEquals(1, sends.get());
    }
}
