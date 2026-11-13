package org.hft.simulation;

import org.hft.gateway.*;
import org.hft.orders.*;
import org.hft.risk.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class GatewayReadinessObservationTest {
    enum Failure { DISCONNECTED, HALTED, UNKNOWN_SEND, INCONSISTENT_UPDATE }

    record Fixture(PreTradeRiskManager risk, GatewayControl gateway, AtomicInteger sends) { }

    private Fixture fixture(OrderGateway.Outcome outcome) {
        var sends = new AtomicInteger();
        var budget = new RiskLimits.Budget(100, Long.MAX_VALUE, 100, Long.MAX_VALUE);
        var risk = new PreTradeRiskManager(new RiskLimits(budget, Map.of("A", budget), Map.of("TEST", budget),
                Long.MAX_VALUE, 10_000_000), token -> {
                    token.verifyDispatch(); sends.incrementAndGet(); return outcome;
                }, () -> 0);
        risk.tradingReady(true);
        risk.marketData("TEST", new PreTradeRiskManager.MarketData(99_900_000, 100_100_000, 0, true));
        return new Fixture(risk, new GatewayControl(risk, () -> 0, 8, 10, 10), sends);
    }

    private GatewayCommand command(String id) {
        return new GatewayCommand("A", new OrderCommand.New(id, "TEST", OwnOrder.Side.BUY, 1,
                BigDecimal.valueOf(10000)), 100);
    }

    private void assertReadOnly(Fixture f) {
        var before = f.risk.snapshot();
        var journal = f.risk.journal();
        int sent = f.sends.get(), queued = f.gateway.queuedCommandCount();
        for (int i = 0; i < 10; i++) {
            assertEquals(before.tradingReady(), f.risk.tradingReady());
            assertEquals(before.reconciliationRequired(), f.risk.reconciliationRequired());
            assertEquals(before.killSwitch(), f.risk.killSwitch());
            var status = f.gateway.status();
            boolean ready = status.state() == GatewayStatus.State.ACTIVE && status.transportConnected() && status.reconciled()
                    && before.tradingReady() && !before.killSwitch() && !before.reconciliationRequired();
            assertEquals(ready, status.tradingReady());
        }
        assertEquals(before, f.risk.snapshot());
        assertEquals(journal, f.risk.journal());
        assertEquals(sent, f.sends.get());
        assertEquals(queued, f.gateway.queuedCommandCount());
    }

    @Test void readinessBlocksNewWithoutChangingRiskOrDispatching() {
        var f = fixture(OrderGateway.Outcome.SENT);
        assertReadOnly(f);
        assertTrue(f.gateway.status().tradingReady());
        f.risk.tradingReady(false);
        assertReadOnly(f);
        assertFalse(f.gateway.status().tradingReady());
        var before = f.risk.snapshot();
        var decision = f.gateway.submit(command("blocked"));
        assertEquals(GatewayDecision.Disposition.REJECTED, decision.disposition());
        assertEquals(GatewayDecision.Reason.NOT_READY, decision.reason());
        assertEquals(before, f.risk.snapshot());
        assertEquals(0, f.sends.get());
        f.risk.tradingReady(true);
        assertTrue(f.gateway.status().tradingReady());
        assertEquals(GatewayDecision.Disposition.SENT, f.gateway.submit(command("ready")).disposition());
        assertEquals(1, f.sends.get());
        assertReadOnly(f);
    }

    @ParameterizedTest @EnumSource(Failure.class)
    void reconciliationStillBlocksAdmission(Failure failure) {
        var f = fixture(failure == Failure.UNKNOWN_SEND ? OrderGateway.Outcome.UNKNOWN : OrderGateway.Outcome.SENT);
        switch (failure) {
            case DISCONNECTED -> f.gateway.onTransportDisconnected();
            case HALTED -> f.gateway.onEvent(new ExecutionJournal.Halt("protocol"));
            case UNKNOWN_SEND -> assertEquals(GatewayDecision.Disposition.UNKNOWN,
                    f.gateway.submit(command("uncertain")).disposition());
            case INCONSISTENT_UPDATE -> assertThrows(RuntimeException.class, () -> f.gateway.onEvent(
                    new OrderUpdate("unknown-ack", OrderUpdate.Kind.ACCEPTED, "missing", "", "ME1", "TEST",
                            OwnOrder.Side.BUY, 1, BigDecimal.valueOf(10000), false)));
        }
        assertTrue(f.risk.reconciliationRequired());
        assertFalse(f.gateway.status().tradingReady());
        assertEquals(GatewayStatus.State.RECONCILING, f.gateway.status().state());
        assertReadOnly(f);
        int sent = f.sends.get();
        assertEquals(GatewayDecision.Reason.RECONCILING, f.gateway.submit(command("blocked")).reason());
        assertEquals(sent, f.sends.get());
        assertEquals(0, f.gateway.queuedCommandCount());
    }

    @Test void resetRequiresReadinessAndExplicitAuthorizationAfterReconciliation() {
        var f = fixture(OrderGateway.Outcome.SENT);
        f.gateway.onTransportDisconnected();
        assertReadOnly(f);
        f.gateway.onTransportReconnected();
        assertFalse(f.gateway.status().tradingReady());
        long epoch = f.gateway.beginReconciliation();
        assertTrue(f.gateway.onReconciliationCompleted(new ReconciliationResult(epoch, true, List.of())));
        assertFalse(f.risk.reconciliationRequired());
        assertFalse(f.gateway.status().tradingReady());
        f.risk.tradingReady(false);
        assertFalse(f.gateway.reset(new GatewayControl.ResetAuthorization("test", true)));
        f.risk.tradingReady(true);
        assertFalse(f.gateway.reset(new GatewayControl.ResetAuthorization("test", false)));
        assertReadOnly(f);
        assertTrue(f.gateway.reset(new GatewayControl.ResetAuthorization("test", true)));
        assertTrue(f.gateway.status().tradingReady());
        assertFalse(f.risk.killSwitch());
        assertReadOnly(f);
        assertEquals(GatewayDecision.Disposition.SENT, f.gateway.submit(command("after-reset")).disposition());
        assertEquals(1, f.sends.get());
    }
}
