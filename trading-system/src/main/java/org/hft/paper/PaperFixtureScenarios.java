package org.hft.paper;

import io.netty.channel.EventLoop;
import org.hft.engine.ApplicationConfiguration;
import org.hft.marketdata.*;
import org.hft.orders.OwnOrder;
import java.util.*;
import java.util.function.*;

/** Logical ordering, no wall-clock delays. The same scenarios run under both existing matching policies. */
public final class PaperFixtureScenarios {
    public record Checkpoint(String scenario,PaperSession.Report paper,Map<String,MarketDataAdapter.View> market) {
        public Checkpoint{market=Map.copyOf(market);}
    }
    private PaperFixtureScenarios(){}
    public static void run(EventLoop owner,ApplicationConfiguration config,FixtureMarketDataAdapter feed,PaperSession paper,
            LongConsumer logicalClock,Consumer<Checkpoint> checkpoint,Runnable completed,Consumer<Throwable> failed){
        var steps=new ArrayDeque<Runnable>();String symbol=config.symbols().getFirst();
        steps.add(()->{paper.observe(feed.views());drain(paper);check(paper.report().orders().size()>=2*config.symbols().size(),"S1 working quotes");save("S1 stable market",feed,paper,checkpoint);
            paper.automaticQuotes(false);paper.kill();drain(paper);check(paper.reconcile(true),"S1 cancel/reconcile reset");});
        steps.add(()->{long ask=ask(feed,symbol);paper.external(symbol,OwnOrder.Side.SELL,2,ask);paper.submit("S2BUY",symbol,OwnOrder.Side.BUY,2,ask);drain(paper);
            check(paper.report().instruments().get(symbol).positionLots()==2,"S2 position");paper.duplicateLastFill();save("S2 marketable order / duplicate ignored",feed,paper,checkpoint);});
        steps.add(()->{long ask=ask(feed,symbol);paper.external(symbol,OwnOrder.Side.SELL,2,ask);paper.submit("S3BUY",symbol,OwnOrder.Side.BUY,5,ask);drain(paper);
            check(paper.report().orders().stream().anyMatch(o->o.clientOrderId().equals("S3BUY")&&o.cumulativeQuantity()==2&&o.remainingQuantity()==3),"S3 partial");
            paper.cancel("S3CANCEL","S3BUY");drain(paper);check(paper.report().reserved().signum()==0,"S3 all exposure released after cancel ack");save("S3 partial fill + cancel",feed,paper,checkpoint);});
        steps.add(()->{var before=paper.report();feed.adverse(symbol);paper.observe(feed.views());drain(paper);
            check(paper.report().equity().compareTo(before.equity())<0,"S4 adverse MTM");
            save("S4 adverse market / markout",feed,paper,checkpoint);});
        steps.add(()->{paper.submit("S5PASSIVE",symbol,OwnOrder.Side.BUY,1,feed.views().get(symbol).levels().bids().getFirst().priceTicks()-10);drain(paper);
            feed.gap(symbol);paper.observe(feed.views());drain(paper);check(!feed.views().get(symbol).ready(),"S5 gap closes readiness");
            paper.kill();drain(paper);check(!paper.reconcile(false),"reset requires authorization");save("S5 gap / kill / confirmed local cancels",feed,paper,checkpoint);feed.recover(symbol);});
        steps.add(()->{paper.observe(feed.views());check(feed.views().get(symbol).ready(),"S5 recovered market");check(paper.reconcile(true),"S5 authorized reset");
            paper.observe(feed.views());paper.unknownNextSend();paper.submit("S5UNKNOWN",symbol,OwnOrder.Side.BUY,1,feed.views().get(symbol).levels().bids().getFirst().priceTicks()-10);drain(paper);
            check(paper.report().reserved().signum()>0,"unknown retains reservation");check(paper.reconcile(true),"unknown authoritative resolution");paper.kill();drain(paper);
            save("S5 recovery / authorized reset / unknown reconciled",feed,paper,checkpoint);completed.run();});
        class Driver implements Runnable {long logical=1_000_000;public void run(){try{logicalClock.accept(logical);logical+=1_000_000;
                if(!steps.isEmpty()){steps.removeFirst().run();if(!steps.isEmpty())owner.execute(this);}
            }catch(Throwable bad){failed.accept(bad);}}}
        // Two owner turns let chunked snapshot construction and buffered replay commit before S1.
        owner.execute(()->owner.execute(new Driver()));
    }
    private static long ask(FixtureMarketDataAdapter f,String s){return f.views().get(s).levels().asks().getFirst().priceTicks();}
    private static void save(String s,FixtureMarketDataAdapter f,PaperSession p,Consumer<Checkpoint> out){var report=p.report();check(report.oracleAgrees(),s+" oracle");out.accept(new Checkpoint(s,report,f.views()));}
    private static void drain(PaperSession p){int turns=0;while(p.pump())if(++turns>100)throw new IllegalStateException("bounded fixture dispatch exhausted");}
    private static void check(boolean ok,String message){if(!ok)throw new IllegalStateException("fixture: "+message);}
}
