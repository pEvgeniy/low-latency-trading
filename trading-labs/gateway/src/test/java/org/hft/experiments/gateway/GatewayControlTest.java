package org.hft.experiments.gateway;

import org.hft.experiments.fix.ExecutionJournal;
import org.hft.experiments.fix.OrderCommand;
import org.hft.experiments.fix.OrderUpdate;
import org.hft.experiments.fix.OwnOrder;
import org.hft.experiments.risk.OrderGateway;
import org.hft.experiments.risk.PreTradeRiskManager;
import org.hft.experiments.risk.RiskLimits;
import org.hft.experiments.risk.RiskSnapshot;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.hft.experiments.gateway.GatewayDecision.Disposition.*;
import static org.hft.experiments.gateway.GatewayDecision.Reason.*;
import static org.hft.experiments.gateway.GatewayStatus.State;
import static org.junit.jupiter.api.Assertions.*;

class GatewayControlTest {
    private static final BigDecimal PRICE = new BigDecimal("250.50");
    private static final class Backend implements OrderGateway {
        final List<OrderCommand> attempts = new ArrayList<>();
        final ArrayDeque<Outcome> outcomes = new ArrayDeque<>();
        @Override public Outcome submit(org.hft.experiments.risk.RiskReservation reservation) {
            reservation.verifyDispatch(); attempts.add(reservation.command());
            return outcomes.isEmpty() ? Outcome.SENT : outcomes.removeFirst();
        }
    }
    private static final class Lab {
        final AtomicLong clock = new AtomicLong(); final Backend backend = new Backend();
        final PreTradeRiskManager risk; final GatewayControl control;
        Lab() { this(32); }
        Lab(int queueCapacity) {
            risk = risk(backend, clock); control = new GatewayControl(risk, clock::get, queueCapacity);
        }
        GatewayDecision submit(String id) { return control.submit(command(id, 100, Long.MAX_VALUE)); }
        void start(String id) { assertEquals(SENT, submit(id).disposition()); control.onEvent(accepted(id, 100)); }
        void advance() { clock.addAndGet(100_000_000); control.drain(); }
        long newAttempts() { return backend.attempts.stream().filter(c -> c instanceof OrderCommand.New).count(); }
        long cancelAttempts() { return backend.attempts.stream().filter(c -> c instanceof OrderCommand.Cancel).count(); }
        RiskSnapshot.Exposure exposure() { return risk.snapshot().positions().get(new RiskSnapshot.PositionKey("A", "TEST")); }
    }
    private static PreTradeRiskManager risk(OrderGateway backend, AtomicLong clock) {
        var budget = new RiskLimits.Budget(10000, Long.MAX_VALUE, 10000, Long.MAX_VALUE);
        var risk = new PreTradeRiskManager(new RiskLimits(budget, Map.of("A", budget), Map.of("TEST", budget), Long.MAX_VALUE, 0), backend, clock::get);
        risk.marketData("TEST", new PreTradeRiskManager.MarketData(2505000, 2505000, 0, true)); risk.tradingReady(true);
        return risk;
    }
    private static GatewayCommand command(String id, long quantity, long deadline) {
        return new GatewayCommand("A", new OrderCommand.New(id, "TEST", OwnOrder.Side.BUY, quantity, PRICE), deadline);
    }
    private static OrderUpdate accepted(String root, long quantity) {
        return new OrderUpdate("A" + root, OrderUpdate.Kind.ACCEPTED, root, "", "X" + root, "TEST", OwnOrder.Side.BUY, quantity, PRICE, false);
    }
    private static OrderUpdate fill(String event, String root, long quantity) {
        return new OrderUpdate(event, OrderUpdate.Kind.FILL, root, "", "X" + root, "TEST", OwnOrder.Side.BUY, quantity, PRICE, false);
    }
    private static OrderUpdate canceled(String event, String root, long quantity) {
        return new OrderUpdate(event, OrderUpdate.Kind.REDUCED, root, "", "X" + root, "TEST", OwnOrder.Side.BUY, quantity, BigDecimal.ZERO, false);
    }
    private static ExecutionJournal.Reconciliation authority(String root, OwnOrder.Status status, long cum, long leaves) {
        return new ExecutionJournal.Reconciliation(root, root, "X" + root, status, 100, cum, leaves, PRICE);
    }
    private static GatewayControl.ResetAuthorization authorized() { return new GatewayControl.ResetAuthorization("test-operator", true); }

    @Test void twentyNewBurstSendsFiveAndQueuesFifteenWithRiskAlreadyReserved() {
        var lab = new Lab(); int sent = 0, queued = 0;
        for (int i = 1; i <= 20; i++) {
            var result = lab.submit("N" + i);
            if (result.disposition() == SENT) sent++;
            if (result.disposition() == QUEUED) queued++;
        }
        assertEquals(5, sent); assertEquals(15, queued); assertEquals(5, lab.newAttempts());
        assertEquals(15, lab.control.status().queued()); assertEquals(2000, lab.exposure().outstandingBuyQty());
        lab.clock.set(99_999_999); lab.control.drain(); assertEquals(5, lab.newAttempts());
        lab.clock.set(100_000_000); lab.control.drain(); assertEquals(6, lab.newAttempts());
        lab.clock.set(200_000_000); lab.control.drain(); assertEquals(7, lab.newAttempts());
        assertEquals(13, lab.control.status().queued());
    }
    @Test void boundedQueueRejectsWithoutCreatingAdditionalReservation() {
        var lab = new Lab(2);
        for (int i = 1; i <= 7; i++) lab.submit("N" + i);
        var before = lab.risk.snapshot();
        var rejected = lab.submit("N8");
        assertEquals(REJECTED, rejected.disposition()); assertEquals(QUEUE_FULL, rejected.reason());
        assertEquals(before, lab.risk.snapshot()); assertEquals(5, lab.newAttempts());
    }
    @Test void queuedDeadlineExpiresWithoutTransportOrAutomaticReturnToTrading() {
        var lab = new Lab(); for (int i = 1; i <= 5; i++) lab.submit("N" + i);
        assertEquals(QUEUED, lab.control.submit(command("STALE", 100, 50_000_000)).disposition());
        lab.clock.set(50_000_000); lab.control.drain();
        assertEquals(NOT_SENT, lab.control.decision("STALE").orElseThrow().disposition());
        assertEquals(EXPIRED, lab.control.decision("STALE").orElseThrow().reason());
        assertEquals(OwnOrder.Status.REJECTED, lab.risk.order("STALE").status());
        assertEquals(500, lab.exposure().outstandingBuyQty());
        lab.advance(); assertEquals(5, lab.newAttempts());
    }
    @Test void killPurgesUnsentNewButPreservesSentExposureAndRechecksQueuedCommands() {
        var lab = new Lab(); for (int i = 1; i <= 6; i++) lab.submit("N" + i);
        lab.control.activateKillSwitch(KillReason.OPERATOR);
        assertEquals(0, lab.control.status().queued()); assertFalse(lab.control.status().tradingReady());
        assertEquals(NOT_SENT, lab.control.decision("N6").orElseThrow().disposition());
        assertEquals(500, lab.exposure().outstandingBuyQty()); // Five sent Pending New remain obligations.
        lab.clock.set(1_000_000_000); lab.control.drain();
        assertEquals(5, lab.newAttempts()); assertEquals(REJECTED, lab.submit("N7").disposition());
    }
    @Test void emergencyCancelsRespectSharedExternalBudgetAndHavePriorityOverOrdinaryQueue() {
        var lab = new Lab(); for (int i = 1; i <= 5; i++) lab.start("N" + i);
        lab.submit("N6");
        var cancel = new GatewayCommand("", new OrderCommand.Cancel("C1", "N1"), Long.MAX_VALUE);
        assertEquals(QUEUED, lab.control.submit(cancel).disposition());
        assertEquals(5, lab.backend.attempts.size());
        lab.advance(); assertEquals(1, lab.cancelAttempts()); assertEquals(5, lab.newAttempts());
        assertInstanceOf(OrderCommand.Cancel.class, lab.backend.attempts.getLast());
        lab.advance(); assertEquals(6, lab.newAttempts());
    }
    @Test void massCancelWaitsForRefillInsteadOfBypassingTheExternalMessageBudget() {
        var lab = new Lab(); for (int i = 1; i <= 5; i++) lab.start("N" + i);
        lab.control.activateKillSwitch(KillReason.OPERATOR); assertEquals(0, lab.cancelAttempts());
        lab.advance(); assertEquals(1, lab.cancelAttempts());
        lab.advance(); assertEquals(2, lab.cancelAttempts());
        assertEquals(500, lab.exposure().outstandingBuyQty());
    }
    @Test void repeatedKillDoesNotCreateRepeatedCancelRequestsOrDoubleAccounting() {
        var lab = new Lab(); lab.start("N1");
        lab.control.activateKillSwitch(KillReason.OPERATOR);
        String firstId = lab.control.status().cancels().get("N1").requestId().orElseThrow();
        for (int i = 0; i < 20; i++) lab.control.activateKillSwitch(KillReason.OPERATOR);
        assertEquals(1, lab.cancelAttempts()); assertEquals(firstId, lab.risk.order("N1").pending().orElseThrow().requestId());
        var trade = fill("T40", "N1", 40); lab.control.onEvent(trade);
        var cancel = canceled("C60", "N1", 60); lab.control.onEvent(cancel);
        var before = lab.risk.snapshot();
        assertFalse(lab.control.onEvent(trade)); assertFalse(lab.control.onEvent(cancel));
        assertEquals(before, lab.risk.snapshot()); assertEquals(40, lab.exposure().position());
        assertEquals(0, lab.exposure().outstandingBuyQty()); assertEquals(State.HALTED, lab.control.status().state());
        lab.clock.set(1_000_000_000); lab.control.drain(); lab.control.activateKillSwitch(KillReason.OPERATOR);
        assertEquals(1, lab.cancelAttempts()); assertFalse(lab.control.status().tradingReady());
    }
    @Test void pendingCancelAtKillIsObservedWithoutAnotherCancelRequest() {
        var lab = new Lab(); lab.start("N1");
        lab.control.submit(new GatewayCommand("", new OrderCommand.Cancel("C1", "N1"), Long.MAX_VALUE));
        lab.control.onEvent(new OrderUpdate("P", OrderUpdate.Kind.CANCEL_PENDING, "C1", "N1", "XN1", "TEST", OwnOrder.Side.BUY, 0, BigDecimal.ZERO, false));
        lab.control.activateKillSwitch(KillReason.OPERATOR);
        assertEquals(1, lab.cancelAttempts()); assertEquals(100, lab.exposure().outstandingBuyQty());
        lab.control.onEvent(fill("T20", "N1", 20));
        assertEquals(20, lab.risk.order("N1").cumQty()); assertEquals(80, lab.exposure().outstandingBuyQty());
        lab.control.onEvent(canceled("C80", "N1", 80));
        assertEquals(20, lab.exposure().position()); assertEquals(0, lab.exposure().outstandingBuyQty());
        assertEquals(State.HALTED, lab.control.status().state());
    }
    @Test void fillDuringMassCancellationMovesPositionAndOnlyConfirmedRemaindersAreReleased() {
        var lab = new Lab(); lab.start("N1"); lab.start("N2");
        lab.control.activateKillSwitch(KillReason.OPERATOR); assertEquals(2, lab.cancelAttempts());
        lab.control.onEvent(fill("T40", "N1", 40));
        assertEquals(40, lab.exposure().position()); assertEquals(160, lab.exposure().outstandingBuyQty());
        lab.control.onEvent(canceled("C60", "N1", 60));
        assertEquals(100, lab.exposure().outstandingBuyQty());
        lab.control.onEvent(canceled("C100", "N2", 100));
        assertEquals(40, lab.exposure().position()); assertEquals(0, lab.exposure().outstandingNotional());
        assertEquals(State.HALTED, lab.control.status().state()); assertFalse(lab.control.reset(authorized()));
    }
    @Test void partiallyFailedMassCancelDoesNotInventCancellationOrRetryOnDuplicateKill() {
        var lab = new Lab(); lab.start("N1"); lab.start("N2");
        lab.backend.outcomes.add(OrderGateway.Outcome.SENT); lab.backend.outcomes.add(OrderGateway.Outcome.DEFINITELY_NOT_SENT);
        lab.control.activateKillSwitch(KillReason.OPERATOR);
        assertEquals(2, lab.cancelAttempts());
        assertEquals(OwnOrder.Status.NEW, lab.risk.order("N2").status());
        assertTrue(lab.risk.order("N2").pending().isEmpty());
        assertEquals(GatewayStatus.CancelState.NOT_SENT, lab.control.status().cancels().get("N2").state());
        lab.control.onEvent(canceled("C1", "N1", 100));
        for (int i = 0; i < 10; i++) { lab.clock.addAndGet(100_000_000); lab.control.activateKillSwitch(KillReason.OPERATOR); }
        assertEquals(2, lab.cancelAttempts()); assertEquals(100, lab.exposure().outstandingBuyQty());
        assertFalse(lab.control.status().tradingReady());
    }
    @Test void unknownCancelOutcomeRetainsReserveAndRequiresReconnectReconciliation() {
        var lab = new Lab(); lab.start("N1"); lab.backend.outcomes.add(OrderGateway.Outcome.UNKNOWN);
        lab.control.activateKillSwitch(KillReason.OPERATOR);
        assertEquals(State.RECONCILING, lab.control.status().state()); assertFalse(lab.control.status().transportConnected());
        assertEquals(100, lab.exposure().outstandingBuyQty()); assertEquals(1, lab.cancelAttempts());
        lab.control.onTransportReconnected(); lab.control.drain(); lab.control.activateKillSwitch(KillReason.OPERATOR);
        assertEquals(1, lab.cancelAttempts()); assertFalse(lab.control.status().tradingReady());
    }
    @Test void disconnectPurgesOnlyLocalQueueAndReconnectDoesNotAutomaticallyResume() {
        var lab = new Lab(); for (int i = 1; i <= 6; i++) lab.submit("N" + i);
        lab.control.onTransportDisconnected(); lab.control.onTransportDisconnected();
        assertEquals(500, lab.exposure().outstandingBuyQty()); assertEquals(0, lab.control.status().queued());
        lab.control.onTransportReconnected(); lab.control.onTransportReconnected();
        assertEquals(State.RECONCILING, lab.control.status().state()); assertFalse(lab.control.status().tradingReady());
        assertEquals(REJECTED, lab.submit("N7").disposition()); assertFalse(lab.control.reset(authorized()));
    }
    @Test void filledPendingCancelAndUnknownNewRequireFullAuthorityAndAuthorizedReset() {
        var lab = new Lab(); lab.start("N1"); lab.control.onEvent(fill("F1", "N1", 100));
        lab.start("N2"); lab.control.submit(new GatewayCommand("", new OrderCommand.Cancel("C2", "N2"), Long.MAX_VALUE));
        lab.control.onEvent(new OrderUpdate("P2", OrderUpdate.Kind.CANCEL_PENDING, "C2", "N2", "XN2", "TEST", OwnOrder.Side.BUY, 0, BigDecimal.ZERO, false));
        lab.backend.outcomes.add(OrderGateway.Outcome.UNKNOWN);
        assertEquals(UNKNOWN, lab.submit("N3").disposition());
        assertEquals(100, lab.exposure().position()); assertEquals(200, lab.exposure().outstandingBuyQty());
        lab.control.onTransportReconnected(); assertFalse(lab.control.status().tradingReady());
        long epoch = lab.control.beginReconciliation();
        var result = new ReconciliationResult(epoch, true, List.of(authority("N1", OwnOrder.Status.FILLED, 100, 0),
                authority("N2", OwnOrder.Status.CANCELED, 20, 0), authority("N3", OwnOrder.Status.NEW, 0, 100)));
        assertTrue(lab.control.onReconciliationCompleted(result));
        assertEquals(120, lab.exposure().position()); assertEquals(100, lab.exposure().outstandingBuyQty());
        assertFalse(lab.control.status().tradingReady()); assertTrue(lab.risk.snapshot().killSwitch());
        var journal = lab.risk.journal(); assertTrue(lab.control.onReconciliationCompleted(result)); assertEquals(journal, lab.risk.journal());
        assertFalse(lab.control.reset(new GatewayControl.ResetAuthorization("operator", false)));
        assertTrue(lab.control.reset(authorized())); assertEquals(State.ACTIVE, lab.control.status().state()); assertTrue(lab.control.status().tradingReady());
        assertEquals(SENT, lab.submit("N4").disposition());
    }
    @Test void reconciliationMismatchAndStaleEpochKeepGatewayBlocked() {
        var lab = new Lab(); lab.start("N1"); lab.control.onTransportDisconnected(); lab.control.onTransportReconnected();
        long oldEpoch = lab.control.beginReconciliation(); long current = lab.control.beginReconciliation();
        var before = lab.risk.snapshot();
        assertFalse(lab.control.onReconciliationCompleted(new ReconciliationResult(oldEpoch, true, List.of(authority("N1", OwnOrder.Status.NEW, 0, 100)))));
        assertFalse(lab.control.onReconciliationCompleted(new ReconciliationResult(current, false, List.of())));
        assertFalse(lab.control.onReconciliationCompleted(new ReconciliationResult(current, true, List.of(authority("N1", OwnOrder.Status.NEW, 0, 99)))));
        assertEquals(before, lab.risk.snapshot()); assertFalse(lab.control.reset(authorized())); assertFalse(lab.control.status().tradingReady());
    }
    @Test void successfulEmptyReconciliationStillNeedsExplicitResetAndFeedReadiness() {
        var lab = new Lab(); lab.control.activateKillSwitch(KillReason.OPERATOR);
        lab.clock.set(1_000_000_000); lab.control.drain(); assertEquals(State.HALTED, lab.control.status().state());
        long epoch = lab.control.beginReconciliation(); assertTrue(lab.control.onReconciliationCompleted(new ReconciliationResult(epoch, true, List.of())));
        assertEquals(State.RECONCILING, lab.control.status().state());
        lab.risk.tradingReady(false); assertFalse(lab.control.reset(authorized()));
        lab.risk.tradingReady(true); assertTrue(lab.control.reset(authorized()));
    }
    @Test void advisoryEvaluateDoesNotReserveOrAuthorizeACommandPastKill() {
        var lab = new Lab(); var command = command("N1", 100, Long.MAX_VALUE);
        for (int i = 0; i < 20; i++) assertEquals(ALLOWED, lab.control.evaluate(command).disposition());
        assertEquals(5, lab.control.status().availableTokens()); assertTrue(lab.risk.orders().isEmpty());
        lab.control.activateKillSwitch(KillReason.OPERATOR);
        assertEquals(REJECTED, lab.control.submit(command).disposition()); assertEquals(0, lab.newAttempts());
    }
    @Test void installedDispatchGuardPreventsRawRiskSubmitBypassAndSecondControlOwner() {
        var lab = new Lab();
        var token = lab.risk.reserveNew("A", (OrderCommand.New) command("BYPASS", 100, Long.MAX_VALUE).command()).reservation().orElseThrow();
        assertEquals(OrderGateway.Outcome.DEFINITELY_NOT_SENT, lab.risk.submit(token)); assertEquals(0, lab.newAttempts());
        assertThrows(IllegalStateException.class, () -> new GatewayControl(lab.risk, lab.clock::get, 32));
    }
    @Test void killAndNewSerializeAtActualDispatchAndNoLaterNewCanSend() throws Exception {
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1); var killStarted = new CountDownLatch(1);
        var killReturned = new CountDownLatch(1); var sends = new AtomicLong(); var clock = new AtomicLong();
        var risk = risk(reservation -> {
            reservation.verifyDispatch();
            if (reservation.command() instanceof OrderCommand.New) {
                sends.incrementAndGet(); entered.countDown();
                try { if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("test timed out"); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
            }
            return OrderGateway.Outcome.SENT;
        }, clock);
        var control = new GatewayControl(risk, clock::get, 32);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var newOrder = pool.submit(() -> control.submit(command("N1", 100, Long.MAX_VALUE)));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var kill = pool.submit(() -> { killStarted.countDown(); control.activateKillSwitch(KillReason.OPERATOR); killReturned.countDown(); });
            assertTrue(killStarted.await(5, TimeUnit.SECONDS)); assertEquals(1, killReturned.getCount());
            release.countDown(); assertEquals(SENT, newOrder.get(5, TimeUnit.SECONDS).disposition()); kill.get(5, TimeUnit.SECONDS);
            for (int i = 2; i <= 20; i++) assertEquals(REJECTED, control.submit(command("N" + i, 100, Long.MAX_VALUE)).disposition());
            assertEquals(1, sends.get()); assertFalse(control.status().tradingReady());
        } finally { release.countDown(); }
    }

    @Test void deadlineIsRecheckedAtTransportBoundaryAfterRiskPreflight() {
        var clock = new AtomicLong(); var jump = new java.util.concurrent.atomic.AtomicBoolean(); var backend = new Backend();
        var budget = new RiskLimits.Budget(10000, Long.MAX_VALUE, 10000, Long.MAX_VALUE);
        var risk = new PreTradeRiskManager(new RiskLimits(budget, Map.of("A", budget), Map.of("TEST", budget), Long.MAX_VALUE, 0),
                backend, () -> { if (jump.getAndSet(false)) clock.set(150_000_000); return clock.get(); });
        risk.marketData("TEST", new PreTradeRiskManager.MarketData(2505000, 2505000, 0, true)); risk.tradingReady(true);
        var control = new GatewayControl(risk, clock::get, 32);
        for (int i = 1; i <= 5; i++) control.submit(command("N" + i, 100, Long.MAX_VALUE));
        control.submit(command("N6", 100, 150_000_000));
        clock.set(100_000_000); jump.set(true); control.drain();
        assertEquals(5, backend.attempts.size());
        assertEquals(EXPIRED, control.decision("N6").orElseThrow().reason());
        assertEquals(OwnOrder.Status.REJECTED, risk.order("N6").status());
    }
    @Test void lateAcceptedAfterKillGetsOneCancelAndLateRejectedGetsNone() {
        var lab = new Lab(); lab.submit("N1"); lab.submit("N2");
        lab.control.activateKillSwitch(KillReason.OPERATOR); assertEquals(0, lab.cancelAttempts());
        lab.control.onEvent(accepted("N1", 100)); assertEquals(1, lab.cancelAttempts());
        lab.control.onEvent(new OrderUpdate("J2", OrderUpdate.Kind.REJECTED, "N2", "", "", "TEST", OwnOrder.Side.BUY, 0, BigDecimal.ZERO, false));
        for (int i = 0; i < 5; i++) lab.control.activateKillSwitch(KillReason.OPERATOR);
        assertEquals(1, lab.cancelAttempts()); assertEquals(100, lab.exposure().outstandingBuyQty());
    }
    @Test void pendingReplaceIsResolvedBeforeEmergencyCancelAndItsReserveRemainsConservative() {
        var lab = new Lab(); lab.start("N1");
        lab.control.submit(new GatewayCommand("", new OrderCommand.Replace("R1", "N1", 120, PRICE), Long.MAX_VALUE));
        lab.control.activateKillSwitch(KillReason.OPERATOR); assertEquals(0, lab.cancelAttempts());
        assertEquals(120, lab.exposure().outstandingBuyQty());
        lab.control.onEvent(fill("T40", "N1", 40)); assertEquals(80, lab.exposure().outstandingBuyQty());
        lab.control.onEvent(new OrderUpdate("U", OrderUpdate.Kind.REPLACED, "R1", "N1", "XNEW", "TEST", OwnOrder.Side.BUY, 80, PRICE, false));
        assertEquals(1, lab.cancelAttempts()); assertEquals("R1", lab.risk.order("N1").pending().orElseThrow().origClOrdId());
        lab.control.onEvent(new OrderUpdate("C", OrderUpdate.Kind.REDUCED, "R1", "", "XNEW", "TEST", OwnOrder.Side.BUY, 80, BigDecimal.ZERO, false));
        assertEquals(40, lab.exposure().position()); assertEquals(0, lab.exposure().outstandingBuyQty());
    }
    @Test void knownLocalCancelFailureCanBeRetriedOnlyByAnExplicitNewRequest() {
        var lab = new Lab(); lab.start("N1"); lab.backend.outcomes.add(OrderGateway.Outcome.DEFINITELY_NOT_SENT);
        lab.control.activateKillSwitch(KillReason.OPERATOR); assertEquals(1, lab.cancelAttempts());
        lab.control.activateKillSwitch(KillReason.OPERATOR); assertEquals(1, lab.cancelAttempts());
        var retry = new GatewayCommand("", new OrderCommand.Cancel("EXPLICIT_RETRY", "N1"), Long.MAX_VALUE);
        assertEquals(SENT, lab.control.submit(retry).disposition()); assertEquals(2, lab.cancelAttempts());
        lab.control.activateKillSwitch(KillReason.OPERATOR); assertEquals(2, lab.cancelAttempts());
        assertEquals(REJECTED, lab.control.submit(retry).disposition());
    }
    @Test void rateBudgetIsNotResetByKillReconciliationOrAuthorizedReset() {
        var lab = new Lab(); lab.start("N1"); lab.control.activateKillSwitch(KillReason.OPERATOR);
        long epoch = lab.control.beginReconciliation();
        assertTrue(lab.control.onReconciliationCompleted(new ReconciliationResult(epoch, true, List.of(authority("N1", OwnOrder.Status.CANCELED, 0, 0)))));
        assertTrue(lab.control.reset(authorized())); assertEquals(3, lab.control.status().availableTokens());
        for (int i = 2; i <= 6; i++) lab.submit("N" + i);
        assertEquals(5, lab.backend.attempts.size()); assertEquals(2, lab.control.status().queued());
    }
    @Test void conflictingAuthorityAfterSuccessInvalidatesResumeUntilFreshReconciliation() {
        var lab = new Lab(); lab.control.activateKillSwitch(KillReason.OPERATOR);
        long epoch = lab.control.beginReconciliation();
        assertTrue(lab.control.onReconciliationCompleted(new ReconciliationResult(epoch, true, List.of())));
        assertFalse(lab.control.onReconciliationCompleted(new ReconciliationResult(epoch, false, List.of())));
        assertFalse(lab.control.reset(authorized()));
        long fresh = lab.control.beginReconciliation();
        assertTrue(lab.control.onReconciliationCompleted(new ReconciliationResult(fresh, true, List.of())));
        assertTrue(lab.control.reset(authorized()));
    }

    @Test void protocolMismatchAfterCompletedAuthorityInvalidatesItsEpoch() {
        var lab = new Lab(); lab.start("N1"); lab.control.activateKillSwitch(KillReason.OPERATOR);
        long epoch = lab.control.beginReconciliation();
        var result = new ReconciliationResult(epoch, true, List.of(authority("N1", OwnOrder.Status.NEW, 0, 100)));
        assertTrue(lab.control.onReconciliationCompleted(result));
        assertThrows(IllegalArgumentException.class, () -> lab.control.onEvent(fill("BAD", "N1", 101)));
        assertTrue(lab.control.status().reconciliationEpoch() > epoch);
        assertFalse(lab.control.onReconciliationCompleted(result)); assertFalse(lab.control.reset(authorized()));
    }
    @Test void brokenClockDuringDrainFailsClosedAndNeverReleasesSentExposure() {
        var lab = new Lab(); for (int i = 1; i <= 6; i++) lab.submit("N" + i);
        lab.clock.set(100); lab.control.status(); lab.clock.set(99);
        assertThrows(IllegalArgumentException.class, lab.control::drain);
        lab.clock.set(100);
        assertEquals(State.RECONCILING, lab.control.status().state()); assertFalse(lab.control.status().tradingReady());
        assertEquals(5, lab.newAttempts()); assertEquals(500, lab.exposure().outstandingBuyQty());
        assertEquals(OwnOrder.Status.REJECTED, lab.risk.order("N6").status());
        lab.clock.set(1_000_000_000); lab.control.drain(); assertEquals(5, lab.newAttempts());
    }
}
