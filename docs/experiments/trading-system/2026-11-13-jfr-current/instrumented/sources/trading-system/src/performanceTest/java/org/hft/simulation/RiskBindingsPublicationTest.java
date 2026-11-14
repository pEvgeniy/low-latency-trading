package org.hft.simulation;

import org.hft.orders.*;
import org.hft.risk.*;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class RiskBindingsPublicationTest {
    private PreTradeRiskManager risk() {
        var global = new RiskLimits.Budget(10, Long.MAX_VALUE, 2, Long.MAX_VALUE);
        var account = new RiskLimits.Budget(10, Long.MAX_VALUE, 1, Long.MAX_VALUE);
        var risk = new PreTradeRiskManager(new RiskLimits(global, Map.of("A", account, "B", account), Map.of("TEST", global),
                Long.MAX_VALUE, 10_000_000), token -> { token.verifyDispatch(); return OrderGateway.Outcome.SENT; }, () -> 0);
        risk.tradingReady(true);
        risk.marketData("TEST", new PreTradeRiskManager.MarketData(99_900_000, 100_100_000, 0, true));
        return risk;
    }

    private void working(PreTradeRiskManager risk, String account, String id) {
        var token = risk.reserveNew(account, new OrderCommand.New(id, "TEST", OwnOrder.Side.BUY, 1,
                BigDecimal.valueOf(10000))).reservation().orElseThrow();
        assertEquals(account, token.account());
        assertEquals(OrderGateway.Outcome.SENT, risk.submit(token));
        risk.onEvent(new OrderUpdate("ack-" + id, OrderUpdate.Kind.ACCEPTED, id, "", "ME-" + id,
                "TEST", OwnOrder.Side.BUY, 1, BigDecimal.valueOf(10000), false));
    }

    @Test void laterPublicationRetainsEarlierAccountBindingsAndDetachedAccountingSnapshots() {
        var risk = risk();
        working(risk, "A", "first");
        var earlier = risk.snapshot();
        working(risk, "B", "second");
        assertFalse(earlier.positions().containsKey(new RiskSnapshot.PositionKey("B", "TEST")));
        var a = risk.reserveCancel(new OrderCommand.Cancel("cancel-A", "first")).reservation().orElseThrow();
        var b = risk.reserveCancel(new OrderCommand.Cancel("cancel-B", "second")).reservation().orElseThrow();
        assertEquals("A", a.account()); assertEquals("B", b.account());
        risk.releaseIfSafe(a); risk.releaseIfSafe(b);
        assertEquals("A", risk.reserveCancel(new OrderCommand.Cancel("retry-A", "first")).reservation().orElseThrow().account());
    }

    @Test void rejectedCandidateDoesNotPublishBindingsOrAccountingAndItsIdRemainsAvailable() {
        var risk = risk();
        working(risk, "A", "first");
        var before = risk.snapshot(); var orders = risk.orders(); var journal = risk.journal();
        var rejected = risk.reserveNew("A", new OrderCommand.New("candidate", "TEST", OwnOrder.Side.BUY, 1,
                BigDecimal.valueOf(10000)));
        assertFalse(rejected.approved()); assertEquals(RiskDecision.Reason.MAX_POSITION, rejected.reason());
        assertEquals(before, risk.snapshot()); assertEquals(orders, risk.orders()); assertEquals(journal, risk.journal());
        working(risk, "B", "candidate");
        assertEquals("B", risk.reserveCancel(new OrderCommand.Cancel("cancel-B", "candidate")).reservation().orElseThrow().account());
        assertEquals("A", risk.reserveCancel(new OrderCommand.Cancel("cancel-A", "first")).reservation().orElseThrow().account());
    }

    @Test void bindingsSurviveRecoveryPublicationWithBothAccounts() {
        var risk = risk();
        working(risk, "A", "first"); working(risk, "B", "second");
        risk.onEvent(new ExecutionJournal.Halt("reconcile"));
        assertTrue(risk.reconciliationRequired());
        risk.reconcile(List.of(
                new ExecutionJournal.Reconciliation("first", "first", "ME-first", OwnOrder.Status.NEW, 1, 0, 1, BigDecimal.valueOf(10000)),
                new ExecutionJournal.Reconciliation("second", "second", "ME-second", OwnOrder.Status.NEW, 1, 0, 1, BigDecimal.valueOf(10000))));
        assertFalse(risk.reconciliationRequired());
        assertEquals("A", risk.reserveCancel(new OrderCommand.Cancel("cancel-A", "first")).reservation().orElseThrow().account());
        assertEquals("B", risk.reserveCancel(new OrderCommand.Cancel("cancel-B", "second")).reservation().orElseThrow().account());
        assertEquals(risk.orders(), ExecutionJournal.replay(risk.journal()).view().orders());
    }
}
