package org.hft.paper;

import io.netty.channel.*;
import io.netty.channel.nio.NioEventLoopGroup;
import org.hft.engine.*;
import org.hft.marketdata.*;
import org.hft.orderbook.L2OrderBook;
import org.hft.orders.*;
import org.hft.gateway.GatewayDecision;
import org.junit.jupiter.api.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
@SuppressWarnings("deprecation")
class PaperSessionTest {
    static final class Harness implements AutoCloseable {
        final EventLoopGroup group=new NioEventLoopGroup(1);
        final EventLoop owner=group.next();
        final AtomicLong time=new AtomicLong(1000);
        final ApplicationConfiguration config;
        final PaperSession paper;
        final Map<String,MarketDataAdapter.View> market=new LinkedHashMap<>();
        Harness(PaperSession.Policy policy)throws Exception {this(policy,"FIFO");}
        Harness(PaperSession.Policy policy,String matching)throws Exception {this(policy,matching,4096);}
        Harness(PaperSession.Policy policy,String matching,int eventCapacity)throws Exception {
            var c=ApplicationConfiguration.load(new String[0]);
            config=new ApplicationConfiguration(c.venue(),c.mode(),c.symbols(),c.initialCash(),c.quantityUnits(),c.strategyParameters(),matching,c.maxOrders(),c.network());paper=new PaperSession(owner,config,time::get,policy,eventCapacity);
            for(String s:config.symbols())market.put(s,view(s,10000,10010,3,true));
            call(()->{paper.automaticQuotes(false);paper.observe(market);return null;});
        }
        MarketDataAdapter.View view(String s,long bid,long ask,long lots,boolean ready){
            return new MarketDataAdapter.View(new InstrumentMetadata(s,new BigDecimal("0.01"),new BigDecimal("0.00000001")),1,time.get(),ready,ready?"SYNCED":"GAP",
                    new L2OrderBook.View(List.of(new L2OrderBook.Level(bid,lots*1000000)),List.of(new L2OrderBook.Level(ask,lots*1000000))),"authority");
        }
        <T>T call(Callable<T> task)throws Exception{return owner.submit(task).get(3,TimeUnit.SECONDS);}
        void buy(String id,long qty,long price)throws Exception{call(()->{paper.submit(id,"BTC-USD",OwnOrder.Side.BUY,qty,price);pump();return null;});}
        void pump(){int limit=0;while(paper.pump())assertTrue(limit++<100);}
        PaperSession.Report report()throws Exception{return call(paper::report);}
        public void close()throws Exception{call(()->{paper.shutdown();pump();return null;});group.shutdownGracefully(0,1,TimeUnit.SECONDS).sync();}
    }
    @Test void initialEmptyBootstrapDoesNotRequireRecoveryAuthorization()throws Exception{try(var h=new Harness(PaperSession.Policy.MARKETABLE_ONLY)){
        h.call(()->{var session=new PaperSession(h.owner,h.config,h.time::get,PaperSession.Policy.MARKETABLE_ONLY);
            var empty=new LinkedHashMap<String,MarketDataAdapter.View>();
            for(var e:h.market.entrySet()){var v=e.getValue();empty.put(e.getKey(),new MarketDataAdapter.View(v.metadata(),0,0,false,"BUFFERING",new L2OrderBook.View(List.of(),List.of()),""));}
            session.observe(empty);assertTrue(session.report().orders().isEmpty());session.observe(h.market);while(session.pump()){}
            assertEquals(4,session.report().orders().size());assertTrue(session.tradingReady());session.shutdown();while(session.pump()){}return null;});
    }}
    @Test void scaleChangeCannotReinterpretExistingOrderOrAccounting()throws Exception{try(var h=new Harness(PaperSession.Policy.MARKETABLE_ONLY)){
        h.buy("WORKING",1,9990);var v=h.market.get("BTC-USD");var changed=new MarketDataAdapter.View(new InstrumentMetadata("BTC-USD",new BigDecimal("0.1"),v.metadata().quantityStep()),2,h.time.get(),true,"SYNCED",v.levels(),"");
        assertThrows(ExecutionException.class,()->h.call(()->{h.paper.observe(Map.of("BTC-USD",changed));return null;}));assertTrue(h.report().killed());assertTrue(h.report().oracleAgrees());
    }}
    @Test void marketableBuyIsPartialAndDoesNotMutatePublicBook()throws Exception{try(var h=new Harness(PaperSession.Policy.MARKETABLE_ONLY)){
        var market=Map.copyOf(h.market);h.buy("BUY",5,10010);var r=h.report();assertEquals(3,r.instruments().get("BTC-USD").positionLots());
        assertEquals(2,r.orders().getFirst().remainingQuantity());assertEquals(0,new BigDecimal("99996.997").compareTo(r.cash()));assertTrue(r.oracleAgrees());assertEquals(market,h.market);
    }}
    @Test void marketableSellAndLimitPriceProtection()throws Exception{try(var h=new Harness(PaperSession.Policy.MARKETABLE_ONLY)){
        h.call(()->{h.paper.submit("SELL","BTC-USD",OwnOrder.Side.SELL,2,10000);h.pump();return null;});assertEquals(-2,h.report().instruments().get("BTC-USD").positionLots());
        h.buy("PASSIVE",2,10009);assertEquals(1,h.report().fills());assertEquals(2,h.report().orders().getLast().remainingQuantity());
    }}
    @Test void unchangedLiquidityCannotBeConsumedRepeatedlyOrByRecovery()throws Exception{try(var h=new Harness(PaperSession.Policy.MARKETABLE_ONLY)){
        h.buy("A",2,10010);h.buy("B",2,10010);h.buy("C",2,10010);assertEquals(3,h.report().instruments().get("BTC-USD").positionLots());
        h.call(()->{h.paper.observe(h.market);return null;});h.buy("D",2,10010);assertEquals(3,h.report().instruments().get("BTC-USD").positionLots());
    }}
    @Test void duplicateFillIsIdempotentAndConfirmsReferenceLedger()throws Exception{try(var h=new Harness(PaperSession.Policy.MARKETABLE_ONLY)){
        h.buy("BUY",2,10010);var before=h.report();h.call(()->{h.paper.duplicateLastFill();return null;});assertEquals(before,h.report());
    }}
    @Test void gapCancelsConfirmedOrdersAndRequiresAuthorizedReset()throws Exception{try(var h=new Harness(PaperSession.Policy.MARKETABLE_ONLY)){
        h.buy("BUY",2,9990);h.call(()->{h.market.put("BTC-USD",h.view("BTC-USD",10000,10010,3,false));h.paper.observe(h.market);h.pump();return null;});
        assertEquals(OwnOrder.Status.CANCELED,h.report().orders().getFirst().status());
        h.call(()->{h.market.put("BTC-USD",h.view("BTC-USD",10000,10010,3,true));h.paper.observe(h.market);return null;});
        assertEquals(GatewayDecision.Disposition.REJECTED,h.call(()->h.paper.submit("BLOCKED","BTC-USD",OwnOrder.Side.BUY,1,9990)).disposition());
        assertFalse(h.call(()->h.paper.reconcile(false)));assertTrue(h.call(()->h.paper.reconcile(true)));h.buy("RESET",1,9990);assertEquals(2,h.report().orders().size());
    }}
    @Test void unknownSendRetainsReservationUntilSimulatorAuthority()throws Exception{try(var h=new Harness(PaperSession.Policy.MARKETABLE_ONLY)){
        h.call(()->{h.paper.unknownNextSend();return null;});h.buy("UNKNOWN",2,9990);assertTrue(h.report().reserved().signum()>0);assertTrue(h.report().killed());
        assertFalse(h.call(()->h.paper.reconcile(false)));assertTrue(h.report().reserved().signum()>0);assertTrue(h.call(()->h.paper.reconcile(true)));
        h.call(()->{h.paper.cancel("C","UNKNOWN");h.pump();return null;});assertEquals(0,h.report().reserved().signum());
    }}
    @Test void killBlocksNewAndShutdownCancelsWorkingOrders()throws Exception{try(var h=new Harness(PaperSession.Policy.MARKETABLE_ONLY)){
        h.buy("WORKING",2,9990);h.call(()->{h.paper.shutdown();h.pump();return null;});assertTrue(h.report().unresolved().isEmpty());assertEquals(0,h.report().reserved().signum());
        assertThrows(ExecutionException.class,()->h.buy("CLOSED",2,9990));
    }}
    @Test void sharedRiskRejectsAcrossDifferentlyPricedInstruments()throws Exception{try(var h=new Harness(PaperSession.Policy.MARKETABLE_ONLY)){
        h.call(()->{h.market.put("BTC-USD",h.view("BTC-USD",100000000,100000010,3,true));h.market.put("ETH-USD",h.view("ETH-USD",10000000,10000010,3,true));h.paper.observe(h.market);return null;});
        h.buy("BIG",9,100000000);var decision=h.call(()->h.paper.submit("OTHER","ETH-USD",OwnOrder.Side.BUY,20,10000000));
        assertEquals(GatewayDecision.Reason.RISK_REJECTED,decision.reason());assertEquals(0,h.report().instruments().get("ETH-USD").positionLots());
    }}
    @Test void staleMarketAndForeignThreadAreRejected()throws Exception{try(var h=new Harness(PaperSession.Policy.MARKETABLE_ONLY)){
        assertThrows(IllegalStateException.class,()->h.paper.unknownNextSend());h.time.set(2_000_000_000L);
        assertEquals(GatewayDecision.Disposition.REJECTED,h.call(()->h.paper.submit("STALE","BTC-USD",OwnOrder.Side.BUY,1,10010)).disposition());assertEquals(0,h.report().fills());
    }}
    @Test void realMatchingPoliciesProduceSamePartialCancelLifecycle()throws Exception{
        for(String policy:List.of("FIFO","PRO_RATA"))try(var h=new Harness(PaperSession.Policy.DETERMINISTIC_EXCHANGE,policy)){
            h.call(()->{h.paper.external("BTC-USD",OwnOrder.Side.SELL,2,10010);return null;});h.buy("A",5,10010);
            h.call(()->{h.paper.cancel("C","A");h.pump();return null;});assertEquals(2,h.report().instruments().get("BTC-USD").positionLots());assertTrue(h.report().oracleAgrees());
        }
    }
    @Test void cancelFillRacePreservesCompletedFill()throws Exception{try(var h=new Harness(PaperSession.Policy.DETERMINISTIC_EXCHANGE)){
        h.buy("A",2,9990);h.call(()->{h.paper.cancel("C","A");h.paper.external("BTC-USD",OwnOrder.Side.SELL,2,9990);h.pump();return null;});
        assertEquals(2,h.report().instruments().get("BTC-USD").positionLots());assertEquals(OwnOrder.Status.FILLED,h.report().orders().getFirst().status());assertTrue(h.report().oracleAgrees());
    }}
    @Test void executionJournalReplaysToIdenticalOrderAuthority()throws Exception{try(var h=new Harness(PaperSession.Policy.MARKETABLE_ONLY)){
        h.buy("A",5,10010);h.call(()->{h.paper.cancel("C","A");h.pump();var audit=h.paper.audit();assertEquals(audit.orders(),ExecutionJournal.replay(audit.journal()).view().orders());return null;});
    }}
    @Test void executionWalksLevelsButNeverExceedsLimit()throws Exception{try(var h=new Harness(PaperSession.Policy.MARKETABLE_ONLY)){
        h.call(()->{var v=h.market.get("BTC-USD");h.market.put("BTC-USD",new MarketDataAdapter.View(v.metadata(),2,h.time.get(),true,"SYNCED",
                new L2OrderBook.View(v.levels().bids(),List.of(new L2OrderBook.Level(10010,1000000),new L2OrderBook.Level(10020,2000000))),"same-authority"));h.paper.observe(h.market);return null;});
        h.buy("LIMIT",5,10015);assertEquals(1,h.report().instruments().get("BTC-USD").positionLots());
        h.buy("DEEP",5,10020);assertEquals(3,h.report().instruments().get("BTC-USD").positionLots());assertTrue(h.report().oracleAgrees());
    }}
    @Test void sharedCashGuardIncludesPreviouslySpentCash()throws Exception{try(var h=new Harness(PaperSession.Policy.MARKETABLE_ONLY)){
        h.call(()->{for(String s:h.config.symbols())h.market.put(s,h.view(s,1000000,1000010,1000,true));h.paper.observe(h.market);return null;});
        h.buy("SPEND",900,1000010);h.call(()->{h.paper.submit("OVER_CASH","ETH-USD",OwnOrder.Side.BUY,200,1000010);h.pump();return null;});
        assertEquals(1,h.report().rejects());assertEquals(0,h.report().instruments().get("ETH-USD").positionLots());assertTrue(h.report().cash().signum()>0);assertTrue(h.report().oracleAgrees());
    }}
    @Test void dispatchBatchIsBoundedAndYieldsBeforeAllCommandsComplete()throws Exception{try(var h=new Harness(PaperSession.Policy.MARKETABLE_ONLY)){
        assertTrue(h.call(()->{for(int i=0;i<100;i++)h.paper.submit("B"+i,"BTC-USD",OwnOrder.Side.BUY,1,9990);return h.paper.pump();}));
        assertTrue(h.report().orders().size()<=64);h.call(()->{h.pump();return null;});assertEquals(100,h.report().orders().size());
    }}
    @Test void emptyPublicSideBlocksPreviouslyReadyInstrument()throws Exception{try(var h=new Harness(PaperSession.Policy.MARKETABLE_ONLY)){
        h.call(()->{var v=h.market.get("BTC-USD");h.market.put("BTC-USD",new MarketDataAdapter.View(v.metadata(),2,h.time.get(),false,"EMPTY",
                new L2OrderBook.View(v.levels().bids(),List.of()),"empty-side"));h.paper.observe(h.market);return null;});
        assertEquals(GatewayDecision.Disposition.REJECTED,h.call(()->h.paper.submit("NOASK","BTC-USD",OwnOrder.Side.BUY,1,10010)).disposition());assertEquals(0,h.report().fills());
    }}
    @Test void unknownShutdownExplicitlyRetainsUnresolvedObligations()throws Exception{try(var h=new Harness(PaperSession.Policy.MARKETABLE_ONLY)){
        h.call(()->{h.paper.unknownNextSend();return null;});h.buy("UNKNOWN",2,9990);h.call(()->{h.paper.shutdown();h.pump();return null;});
        assertEquals(List.of("UNKNOWN"),h.report().unresolved());assertTrue(h.report().reserved().signum()>0);
    }}
    @Test void criticalExecutionOverflowFailsLoudlyAndRetainsRisk()throws Exception{try(var h=new Harness(PaperSession.Policy.MARKETABLE_ONLY,"FIFO",2)){
        var failure=assertThrows(ExecutionException.class,()->h.call(()->{
            var v=h.market.get("BTC-USD");var asks=new ArrayList<L2OrderBook.Level>();for(int i=0;i<3;i++)asks.add(new L2OrderBook.Level(10010+i,1000000));
            h.market.put("BTC-USD",new MarketDataAdapter.View(v.metadata(),2,h.time.get(),true,"SYNCED",new L2OrderBook.View(v.levels().bids(),asks),"many-levels"));h.paper.observe(h.market);
            h.paper.submit("FLOOD","BTC-USD",OwnOrder.Side.BUY,3,10012);h.paper.pump();return null;}));
        assertTrue(failure.getCause().getMessage().contains("overflow"));assertTrue(h.report().killed());assertFalse(h.report().unresolved().isEmpty());assertTrue(h.report().reserved().signum()>0);
    }}
}
