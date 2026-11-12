package org.hft.experiments.strategy;

import org.hft.experiments.fix.*;
import org.hft.experiments.gateway.*;
import org.hft.experiments.matching.*;
import org.hft.experiments.matching.adapters.MarketDataOutputAdapter;
import org.hft.experiments.risk.*;
import org.hft.experiments.orderbook.L2Projection;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

class StrategyIntegrationTest {
    private static final class Lab {
        final AtomicLong clock = new AtomicLong(); MarketSnapshot market;
        final MatchingExchange exchange; final PreTradeRiskManager risk; final GatewayControl gateway; final QuoteManager manager;
        Lab() { this(new FifoAllocationPolicy(),100); }
        Lab(AllocationPolicy policy, long maxOrder) {
            var p = StrategyParameters.defaults(); exchange = new MatchingExchange("TEST",policy,() -> market,clock::get,p.maxMarketAgeNanos());
            var budget = new RiskLimits.Budget(maxOrder,Long.MAX_VALUE,100,Long.MAX_VALUE);
            risk = new PreTradeRiskManager(new RiskLimits(budget,Map.of("A",budget),Map.of("TEST",budget),p.maxMarketAgeNanos(),10_000_000),exchange,clock::get);
            risk.tradingReady(true); gateway = new GatewayControl(risk,clock::get,32);
            manager = new QuoteManager("A","TEST",risk,gateway,clock::get,p); exchange.bind(manager,gateway);
        }
        void market(long bid, long ask) { market = new MarketSnapshot("TEST",bid,ask,clock.get(),clock.get(),true); manager.onMarket(market); }
        void start() { market(10000,10002); exchange.receiveAll(); check(); }
        void second() { clock.addAndGet(1_000_000_000); }
        void settle() { exchange.receiveAll(); manager.onTimer(); exchange.receiveAll(); check(); }
        long newAttempts() { return exchange.attempts().stream().filter(c -> c instanceof OrderCommand.New).count(); }
        RiskSnapshot.Exposure exposure() { return risk.snapshot().positions().get(new RiskSnapshot.PositionKey("A","TEST")); }
        void check() {
            var expected = MarketDataOutputAdapter.project(exchange.book()); assertEquals(expected,exchange.reconstructed());
            assertEquals(new L2Projection(expected).snapshot(),new L2Projection(exchange.reconstructed()).snapshot());
            assertEquals(manager.snapshot().position(),manager.inventory().position());
            if (exposure()!=null) { assertTrue(exposure().worstLong()<=100); assertTrue(exposure().worstShort()>=-100); }
        }
        void seed(String id,long quantity) {
            assertEquals(GatewayDecision.Disposition.SENT,gateway.submit(new GatewayCommand("A",new OrderCommand.New(id,"TEST",OwnOrder.Side.BUY,quantity,BigDecimal.valueOf(9999)),Long.MAX_VALUE)).disposition());
            exchange.receiveAll();
        }
    }

    @Test void pendingNewNeverCreatesDuplicateAndSubThresholdMoveDoesNotRequote() {
        var l = new Lab(); l.market(10000,10002); assertEquals(2,l.exchange.inFlight());
        for (int i=0;i<10;i++) l.manager.onTimer(); assertEquals(2,l.newAttempts());
        l.exchange.receiveAll(); l.market(10001,10003); assertEquals(2,l.exchange.attempts().size());
        assertEquals(0,l.manager.snapshot().cancelRequests()); assertEquals(0,l.manager.snapshot().fillCount()); l.check();
    }
    @Test void cancelAckBeforeNewAndPartialFillDuringCancelPreservesRisk() {
        var l = new Lab(); l.start(); String oldBid = l.manager.workingRoots().get(OwnOrder.Side.BUY);
        l.market(10003,10005); assertEquals(2,l.exchange.inFlight());
        for(int i=0;i<5;i++) l.manager.onTimer(); assertEquals(2,l.newAttempts());
        l.exchange.aggress(MatchingOrder.Side.SELL,9999,4);
        assertEquals(4,l.manager.snapshot().position()); assertEquals(6,l.exposure().outstandingBuyQty());
        assertEquals(OwnOrder.Action.CANCEL,l.risk.order(oldBid).pending().orElseThrow().action());
        l.exchange.receiveAll(); assertEquals(OwnOrder.Status.CANCELED,l.risk.order(oldBid).status());
        assertEquals(6,l.risk.order(oldBid).canceledRemainder()); assertEquals(0,l.exposure().outstandingBuyQty());
        l.clock.addAndGet(100_000_000); l.manager.onTimer(); l.exchange.receiveAll();
        assertNotEquals(oldBid,l.manager.workingRoots().get(OwnOrder.Side.BUY)); assertEquals(4,l.manager.snapshot().position()); l.check();
    }
    @Test void fullFillDuringCancelResolvesCancelRejectWithoutResurrectingOrder() {
        var l = new Lab(); l.start(); String root=l.manager.workingRoots().get(OwnOrder.Side.BUY);
        l.market(10003,10005); l.exchange.aggress(MatchingOrder.Side.SELL,9999,10);
        assertTrue(l.risk.order(root).pending().isPresent()); l.exchange.receiveAll();
        assertEquals(OwnOrder.Status.FILLED,l.risk.order(root).status()); assertTrue(l.risk.order(root).pending().isEmpty());
        assertEquals(10,l.manager.snapshot().position()); l.check();
    }
    @Test void duplicateExecutionDoesNotChangeCashPositionRiskOrJournal() {
        var l = new Lab(); l.start(); l.exchange.aggress(MatchingOrder.Side.SELL,9999,4);
        var fill=l.exchange.reports().stream().filter(r -> r.kind()==OrderUpdate.Kind.FILL).findFirst().orElseThrow();
        var before=l.manager.snapshot(); var risk=l.risk.snapshot(); var journal=l.risk.journal();
        assertFalse(l.manager.onExecution(fill)); assertFalse(l.manager.onExecution(fill));
        assertEquals(before,l.manager.snapshot()); assertEquals(risk,l.risk.snapshot()); assertEquals(journal,l.risk.journal());
    }
    @Test void killAndStaleMarketBlockNewWhileCancellationRetainsReservationsUntilAck() {
        for(boolean kill:new boolean[]{true,false}) {
            var l=new Lab(); l.start(); long sent=l.newAttempts();
            if(kill) l.gateway.activateKillSwitch(KillReason.OPERATOR); else l.clock.set(1_000_000_001);
            l.manager.onTimer(); assertEquals(10,l.exposure().outstandingBuyQty()); assertEquals(10,l.exposure().outstandingSellQty());
            l.exchange.receiveAll(); l.manager.onTimer(); assertEquals(sent,l.newAttempts());
            assertEquals(0,l.exposure().outstandingBuyQty()); assertEquals(0,l.exposure().outstandingSellQty()); l.check();
        }
    }
    @Test void throttleUsesSameFiveTokenBudgetAndWaitsForRefill() {
        var l=new Lab(); l.start(); l.market(10003,10005); l.exchange.receiveAll(); l.manager.onTimer(); l.exchange.receiveAll();
        assertEquals(5,l.exchange.attempts().size()); for(int i=0;i<20;i++) l.manager.onTimer();
        assertEquals(5,l.exchange.attempts().size()); l.clock.set(100_000_000); l.manager.onTimer(); l.exchange.receiveAll();
        assertEquals(6,l.exchange.attempts().size()); l.check();
    }
    @Test void actualRiskManagerRejectsOverlargeQuotesAndStrategyCountsRejections() {
        var l=new Lab(new FifoAllocationPolicy(),5); l.market(10000,10002);
        assertEquals(0,l.newAttempts()); assertEquals(2,l.manager.snapshot().riskRejects());
        assertTrue(l.manager.workingRoots().isEmpty()); assertTrue(l.risk.orders().isEmpty());
    }
    @Test void position95PlusOutstandingBuy5CannotCreateAnotherBuy10() {
        var l=new Lab(); l.market=new MarketSnapshot("TEST",10000,10002,0,0,true);
        l.risk.marketData("TEST",new PreTradeRiskManager.MarketData(100_000_000,100_020_000,0,true));
        l.seed("SEED",95); l.exchange.aggress(MatchingOrder.Side.SELL,9999,95); l.seed("OUT",5);
        long buys=l.exchange.attempts().stream().filter(c -> c instanceof OrderCommand.New n && n.side()==OwnOrder.Side.BUY).count();
        l.manager.onMarket(l.market); l.exchange.receiveAll();
        assertTrue(l.manager.desired().bid().isEmpty()); assertEquals(95,l.manager.snapshot().position()); assertEquals(100,l.exposure().worstLong());
        assertEquals(buys,l.exchange.attempts().stream().filter(c -> c instanceof OrderCommand.New n && n.side()==OwnOrder.Side.BUY).count()); l.check();
    }
    @Test void unknownSendReconnectAndReconciliationNeedAuthorizedResetWithoutDuplicatingBuy() {
        var l=new Lab(); l.exchange.nextOutcome(OrderGateway.Outcome.UNKNOWN); l.market(10000,10002);
        assertEquals(1,l.newAttempts()); assertEquals(10,l.exposure().outstandingBuyQty());
        String root=l.manager.workingRoots().get(OwnOrder.Side.BUY);
        for(int i=0;i<5;i++) l.manager.onTimer(); l.gateway.onTransportReconnected(); l.manager.onTimer();
        assertFalse(l.gateway.status().tradingReady()); assertEquals(1,l.newAttempts());
        l.exchange.holdReports(); l.exchange.receiveAll(); long epoch=l.gateway.beginReconciliation();
        assertTrue(l.manager.onReconciliationCompleted(new ReconciliationResult(epoch,true,l.exchange.authority())));
        l.exchange.resumeReportsAfterReconciliation();
        l.manager.onTimer(); assertFalse(l.gateway.status().tradingReady()); assertEquals(1,l.newAttempts());
        assertFalse(l.gateway.reset(new GatewayControl.ResetAuthorization("operator",false)));
        assertTrue(l.gateway.reset(new GatewayControl.ResetAuthorization("operator",true))); l.manager.onTimer(); l.exchange.receiveAll();
        assertEquals(root,l.manager.workingRoots().get(OwnOrder.Side.BUY)); assertEquals(2,l.newAttempts()); l.check();
    }
    @Test void reconciliationCannotInventUnpricedCashForMissingExecutions() {
        var l=new Lab(); l.start(); l.gateway.onTransportDisconnected(); l.gateway.onTransportReconnected(); long epoch=l.gateway.beginReconciliation();
        var old=l.exchange.authority().getFirst();
        var changed=new ExecutionJournal.Reconciliation(old.rootId(),old.acceptedClOrdId(),old.exchangeOrderId(),OwnOrder.Status.PARTIALLY_FILLED,10,5,5,old.price());
        assertFalse(l.manager.onReconciliationCompleted(new ReconciliationResult(epoch,true,List.of(changed))));
        assertFalse(l.gateway.status().tradingReady()); assertEquals(0,l.manager.snapshot().cash());
    }
    @Test void observedTouchAloneDoesNotExecuteAndNonCrossingAggressorDoesNotFill() {
        var l=new Lab(); l.start(); l.market(9998,10000);
        assertEquals(0,l.manager.snapshot().position()); l.exchange.aggress(MatchingOrder.Side.SELL,10000,10);
        assertEquals(0,l.manager.snapshot().fillCount()); assertEquals(0,l.manager.snapshot().cash()); l.check();
    }

    @Test void partialManagedBuyAt95KeepsOnlyItsReservedRemainder5WithoutAnotherNew() {
        var l=new Lab(); l.market=new MarketSnapshot("TEST",10000,10002,0,0,true);
        l.risk.marketData("TEST",new PreTradeRiskManager.MarketData(100_000_000,100_020_000,0,true));
        l.seed("SEED",90); l.exchange.aggress(MatchingOrder.Side.SELL,9999,90); l.manager.onMarket(l.market); l.exchange.receiveAll();
        String root=l.manager.workingRoots().get(OwnOrder.Side.BUY); l.exchange.aggress(MatchingOrder.Side.SELL,l.risk.order(root).price().longValueExact(),5);
        long attempts=l.newAttempts(); l.manager.onTimer();
        assertEquals(95,l.manager.snapshot().position()); assertEquals(5,l.exposure().outstandingBuyQty());
        assertEquals(100,l.exposure().worstLong()); assertEquals(attempts,l.newAttempts());
        assertEquals(root,l.manager.workingRoots().get(OwnOrder.Side.BUY)); assertTrue(l.risk.order(root).pending().isEmpty()); l.check();
    }

    @Test void pricedMissingMatchingFillRecoversCashAtomicallyAndLateDuplicateIsHarmless() {
        var l=new Lab(); l.exchange.nextOutcome(OrderGateway.Outcome.UNKNOWN); l.market(10000,10002);
        l.exchange.holdReports(); l.exchange.receiveAll(); l.exchange.aggress(MatchingOrder.Side.SELL,9999,4);
        assertEquals(0,l.manager.snapshot().position()); assertEquals(10,l.exposure().outstandingBuyQty());
        l.gateway.onTransportReconnected(); long epoch=l.gateway.beginReconciliation();
        var authority=new ReconciliationResult(epoch,true,l.exchange.authority());
        assertFalse(l.manager.onReconciliationCompleted(authority)); assertEquals(0,l.manager.snapshot().cash());
        var fills=l.exchange.recoveredExecutions(); assertEquals(1,fills.size());
        assertTrue(l.manager.onReconciliationCompleted(authority,fills));
        assertEquals(4,l.manager.snapshot().position()); assertEquals(-79992,l.manager.snapshot().cash());
        assertEquals(6,l.exposure().outstandingBuyQty()); assertFalse(l.gateway.status().tradingReady());
        var before=l.manager.snapshot(); assertFalse(l.manager.onExecution(fills.getFirst())); assertEquals(before,l.manager.snapshot());
        assertTrue(l.manager.onReconciliationCompleted(authority,fills)); assertEquals(before,l.manager.snapshot());
        l.exchange.resumeReportsAfterReconciliation();
        assertTrue(l.gateway.reset(new GatewayControl.ResetAuthorization("operator",true))); l.check();
    }

    @Test void unknownCancelKeepsOldLiabilityAndDoesNotStartReplacement() {
        var l=new Lab(); l.start(); long newCount=l.newAttempts(); l.exchange.nextOutcome(OrderGateway.Outcome.UNKNOWN);
        l.market(10003,10005); assertEquals(10,l.exposure().outstandingBuyQty());
        int attempts=l.exchange.attempts().size(); for(int i=0;i<5;i++) l.manager.onTimer();
        assertEquals(attempts,l.exchange.attempts().size()); assertEquals(newCount,l.newAttempts());
        l.exchange.holdReports(); l.exchange.receiveAll(); l.gateway.onTransportReconnected(); long epoch=l.gateway.beginReconciliation();
        assertTrue(l.manager.onReconciliationCompleted(new ReconciliationResult(epoch,true,l.exchange.authority())));
        assertEquals(0,l.exposure().outstandingBuyQty()); assertFalse(l.gateway.status().tradingReady());
    }

    @Test void conflictingExecutionAndAccountingOverflowFailClosedWithoutChangingCash() {
        var l=new Lab(); l.start(); l.exchange.aggress(MatchingOrder.Side.SELL,9999,4);
        var fill=l.exchange.reports().stream().filter(r -> r.kind()==OrderUpdate.Kind.FILL).findFirst().orElseThrow(); var before=l.manager.snapshot();
        var conflict=new OrderUpdate(fill.eventId(),fill.kind(),fill.clOrdId(),fill.origClOrdId(),fill.exchangeOrderId(),fill.symbol(),fill.side(),3,fill.price(),false);
        assertThrows(IllegalArgumentException.class,() -> l.manager.onExecution(conflict)); assertEquals(before,l.manager.snapshot()); assertFalse(l.gateway.status().tradingReady());
        var c=new Lab(); c.start(); String root=c.manager.workingRoots().get(OwnOrder.Side.BUY); var order=c.risk.order(root);
        var huge=new OrderUpdate("OVERFLOW",OrderUpdate.Kind.FILL,root,"",order.exchangeOrderId(),"TEST",OwnOrder.Side.BUY,1,BigDecimal.valueOf(Long.MAX_VALUE),false);
        assertThrows(ArithmeticException.class,() -> c.manager.onExecution(huge)); assertEquals(0,c.manager.snapshot().cash());
        assertEquals(0,c.manager.snapshot().position()); assertFalse(c.gateway.status().tradingReady());
    }

    @Test void sellAdverseSelectionHasSymmetricNegativeMarkoutAndMtm() {
        var l=new Lab(); l.start(); l.exchange.aggress(MatchingOrder.Side.BUY,10003,10);
        assertEquals(40,l.manager.snapshot().markToMarketPnL()); l.second(); l.market(10020,10022); l.settle();
        assertEquals(-10,l.manager.snapshot().position()); assertEquals(200060,l.manager.snapshot().cash());
        assertEquals(-360,l.manager.snapshot().markToMarketPnL()); assertEquals(1,l.manager.snapshot().negativeMarkouts());
    }

    @Test void oneCancelAckCannotStartNewAskCrossingStillLivePendingBid() {
        var l=new Lab(); l.start(); String oldBid=l.manager.workingRoots().get(OwnOrder.Side.BUY);
        l.market(9980,9982); assertEquals(2,l.exchange.inFlight());
        assertTrue(l.exchange.receiveLast()); // Ask canceled first; the old bid can still fill at 9999.
        l.manager.onTimer(); assertEquals(2,l.newAttempts());
        assertTrue(l.risk.order(oldBid).pending().isPresent()); assertEquals(0,l.manager.snapshot().fillCount());
        assertTrue(l.exchange.receiveNext()); l.manager.onTimer(); l.exchange.receiveAll();
        l.clock.addAndGet(100_000_000); l.manager.onTimer(); l.exchange.receiveAll();
        assertEquals(0,l.manager.snapshot().fillCount()); l.check();
    }

    private static Lab stable(AllocationPolicy policy) {
        var l=new Lab(policy,100); l.start();
        for(int cycle=0;cycle<5;cycle++) {
            l.second(); l.market(10000,10002);
            l.exchange.aggress(MatchingOrder.Side.SELL,9999,10); l.manager.onTimer(); l.exchange.receiveAll();
            l.exchange.aggress(MatchingOrder.Side.BUY,10003,10); l.manager.onTimer(); l.exchange.receiveAll(); l.check();
        }
        assertEquals(0,l.manager.snapshot().position()); assertEquals(400,l.manager.snapshot().cash());
        assertEquals(400,l.manager.snapshot().markToMarketPnL()); assertEquals(50,l.manager.snapshot().totalBuyQty());
        assertEquals(50,l.manager.snapshot().totalSellQty()); assertEquals(10,l.manager.snapshot().fillCount()); return l;
    }
    private static Lab directional(AllocationPolicy policy) {
        var l=new Lab(policy,100);
        for(int step=0;step<12;step++) {
            l.second(); l.market(10000-step*10,10002-step*10); l.settle();
            long expectedAsk=10001-step*10-Math.floorDiv(l.manager.snapshot().position(),40)+2;
            assertEquals(expectedAsk,l.manager.desired().ask().orElseThrow().priceTicks());
            var bid=l.manager.workingRoots().get(OwnOrder.Side.BUY);
            if(bid!=null && !l.risk.order(bid).terminal()) {
                var quote=l.risk.order(bid); l.exchange.aggress(MatchingOrder.Side.SELL,quote.price().longValueExact(),quote.leavesQty());
            }
            l.check();
        }
        assertEquals(100,l.manager.snapshot().position()); assertTrue(l.manager.desired().bid().isEmpty());
        assertTrue(l.manager.snapshot().markToMarketPnL()<0); assertTrue(l.manager.snapshot().negativeMarkouts()>0);
        assertEquals(9891,l.manager.desired().ask().orElseThrow().priceTicks()); return l;
    }
    private static Lab adverse(AllocationPolicy policy) {
        var l=new Lab(policy,100); l.start(); l.exchange.aggress(MatchingOrder.Side.SELL,9999,10);
        assertEquals(40,l.manager.snapshot().markToMarketPnL()); l.second(); l.market(9980,9982); l.settle();
        assertEquals(-199980,l.manager.snapshot().cash()); assertEquals(10,l.manager.snapshot().position());
        assertEquals(-360,l.manager.snapshot().markToMarketPnL()); assertEquals(1,l.manager.snapshot().negativeMarkouts()); return l;
    }
    @Test void allThreeScenariosUseRealMatchingFillsAndReplayExactlyUnderBothPolicies() {
        for(var policy:List.<AllocationPolicy>of(new FifoAllocationPolicy(),new ProRataAllocationPolicy())) {
            for(int scenario=1;scenario<=3;scenario++) {
                var a=scenario==1?stable(policy):scenario==2?directional(policy):adverse(policy);
                var b=scenario==1?stable(policy):scenario==2?directional(policy):adverse(policy);
                assertEquals(a.manager.snapshot(),b.manager.snapshot()); assertEquals(a.exchange.reports(),b.exchange.reports());
                assertEquals(a.exchange.results(),b.exchange.results()); assertEquals(a.exchange.book(),b.exchange.book());
                assertEquals(a.risk.journal(),b.risk.journal()); assertEquals(a.risk.orders(),ExecutionJournal.replay(a.risk.journal()).view().orders());
            }
        }
    }
}
