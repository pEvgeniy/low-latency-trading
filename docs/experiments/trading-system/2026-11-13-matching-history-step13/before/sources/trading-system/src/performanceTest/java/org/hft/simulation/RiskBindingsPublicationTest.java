package org.hft.simulation;

import org.hft.orders.*;
import org.hft.risk.*;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class RiskBindingsPublicationTest {
    private PreTradeRiskManager risk() {
        return risk(token -> { token.verifyDispatch(); return OrderGateway.Outcome.SENT; });
    }

    private PreTradeRiskManager risk(OrderGateway gateway) {
        var global = new RiskLimits.Budget(10, Long.MAX_VALUE, 2, Long.MAX_VALUE);
        var account = new RiskLimits.Budget(10, Long.MAX_VALUE, 1, Long.MAX_VALUE);
        var risk = new PreTradeRiskManager(new RiskLimits(global, Map.of("A", account, "B", account), Map.of("TEST", global),
                Long.MAX_VALUE, 10_000_000), gateway, () -> 0);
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

    @Test void unknownSendRetainsBothBindingsAndReservesUntilTrustedReconciliation() {
        var risk = risk(token -> {
            token.verifyDispatch();
            return token.requestId().equals("uncertain") ? OrderGateway.Outcome.UNKNOWN : OrderGateway.Outcome.SENT;
        });
        working(risk, "A", "first");
        var before = risk.snapshot();
        var token = risk.reserveNew("B", new OrderCommand.New("uncertain", "TEST", OwnOrder.Side.BUY, 1,
                BigDecimal.valueOf(10000))).reservation().orElseThrow();
        assertEquals(OrderGateway.Outcome.UNKNOWN, risk.submit(token));
        var unknown = risk.snapshot();
        assertEquals(RiskReservation.State.UNKNOWN, unknown.reservations().get("uncertain"));
        assertEquals(1, unknown.accounts().get("A").grossWorstPosition());
        assertEquals(1, unknown.accounts().get("B").grossWorstPosition());
        assertEquals(2, unknown.global().grossWorstPosition());
        assertEquals(0, before.accounts().get("B").grossWorstPosition());
        var newCommand = new OrderCommand.New("blocked", "TEST", OwnOrder.Side.BUY, 1, BigDecimal.valueOf(10000));
        assertEquals(RiskDecision.Reason.RECONCILIATION_REQUIRED, risk.reserveNew("A", newCommand).reason());
        risk.reconcile(List.of(
                new ExecutionJournal.Reconciliation("first", "first", "ME-first", OwnOrder.Status.NEW, 1, 0, 1, BigDecimal.valueOf(10000)),
                new ExecutionJournal.Reconciliation("uncertain", "uncertain", "ME-uncertain", OwnOrder.Status.NEW, 1, 0, 1, BigDecimal.valueOf(10000))));
        assertEquals(RiskReservation.State.RECONCILED, risk.snapshot().reservations().get("uncertain"));
        var cancelA = risk.reserveCancel(new OrderCommand.Cancel("cancel-A", "first")).reservation().orElseThrow();
        var cancelB = risk.reserveCancel(new OrderCommand.Cancel("cancel-B", "uncertain")).reservation().orElseThrow();
        assertEquals("A", cancelA.account()); assertEquals("B", cancelB.account());
        assertEquals(2, risk.snapshot().global().grossWorstPosition());
        risk.releaseIfSafe(cancelA); risk.releaseIfSafe(cancelB);
        assertEquals(risk.orders(), ExecutionJournal.replay(risk.journal()).view().orders());
    }

    @Test void concurrentDuplicateFromAnotherAccountCannotReplaceWinningBinding() throws Exception {
        var risk = risk(); var start = new CountDownLatch(1);
        var command = new OrderCommand.New("race", "TEST", OwnOrder.Side.BUY, 1, BigDecimal.valueOf(10000));
        try (var executor = Executors.newFixedThreadPool(2)) {
            var a = executor.submit(() -> { assertTrue(start.await(5, TimeUnit.SECONDS)); return risk.reserveNew("A", command); });
            var b = executor.submit(() -> { assertTrue(start.await(5, TimeUnit.SECONDS)); return risk.reserveNew("B", command); });
            start.countDown();
            var decisions = List.of(a.get(5, TimeUnit.SECONDS), b.get(5, TimeUnit.SECONDS));
            assertEquals(1, decisions.stream().filter(RiskDecision::approved).count());
            var rejected = decisions.stream().filter(d -> !d.approved()).findFirst().orElseThrow();
            assertEquals(RiskDecision.Reason.DUPLICATE_REQUEST, rejected.reason());
            var token = decisions.stream().filter(RiskDecision::approved).findFirst().orElseThrow().reservation().orElseThrow();
            var snapshot = risk.snapshot();
            assertEquals(1, snapshot.accounts().get(token.account()).grossWorstPosition());
            assertEquals(0, snapshot.accounts().get(token.account().equals("A") ? "B" : "A").grossWorstPosition());
            assertEquals(1, snapshot.orders().size()); assertEquals(1, snapshot.reservations().size());
            assertEquals(1, risk.journal().size());
            assertEquals(OrderGateway.Outcome.SENT, risk.submit(token));
            risk.onEvent(new OrderUpdate("ack-race", OrderUpdate.Kind.ACCEPTED, "race", "", "ME-race", "TEST",
                    OwnOrder.Side.BUY, 1, BigDecimal.valueOf(10000), false));
            assertEquals(token.account(), risk.reserveCancel(new OrderCommand.Cancel("cancel-race", "race"))
                    .reservation().orElseThrow().account());
            assertEquals(risk.orders(), ExecutionJournal.replay(risk.journal()).view().orders());
        }
    }
}
