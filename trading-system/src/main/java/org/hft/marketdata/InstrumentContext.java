package org.hft.marketdata;

import io.netty.channel.EventLoop;
import io.netty.util.concurrent.ScheduledFuture;
import org.hft.engine.NettyConfiguration;
import org.hft.marketdata.binance.BinanceDepthDecoder;
import org.hft.orderbook.L2OrderBook;
import org.hft.strategy.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** One symbol's bounded synchronization state. All access belongs to the supplied EventLoop. */
public final class InstrumentContext {
    public enum State { BUFFERING,SNAPSHOT_REQUESTED,REPLAYING,SYNCED,DESYNCHRONIZED,RECOVERING,FAILED,STOPPED }
    public record Status(String symbol,State state,long generation,long lastUpdateId,long receivedFrames,long depthUpdates,
            long snapshotAttempts,long recoveryCount,long sequenceGaps,long invalidMessages,long duplicates,int buffered,
            long shadowDecisions,long exchangeMillis,long lastReceiveAgeNanos,String bid,String ask,String spread,String mid,
            String shadowBid,String shadowAsk,String shadowReason,long hypotheticalInventory,boolean bookReady,String reason,List<State> transitions) {
        public Status { transitions=List.copyOf(transitions); }
    }
    private final EventLoop owner;
    private final InstrumentMetadata metadata;
    private final NettyConfiguration config;
    private final BinanceDepthDecoder decoder;
    private final MarketDataRouter.SnapshotSource source;
    private final LongSupplier clock;
    private final ShadowStrategyAdapter strategy;
    private final ArrayDeque<BinanceDepthDecoder.Update> pending=new ArrayDeque<>();
    private final ArrayDeque<State> transitions=new ArrayDeque<>();
    private L2OrderBook book,candidate;
    private State state=State.BUFFERING;
    private long generation,last,bufferBytes,received,applied,snapshots,recoveries,gaps,invalid,duplicates,decisions;
    private long lastReceive=-1,lastFresh=-1,exchangeMillis,candidateLast;
    private boolean connected,bridged,replayScheduled;
    private int attempt;
    private String reason="bootstrap";
    private QuoteDecision decision;
    private ScheduledFuture<?> retry,timeout;

    public InstrumentContext(EventLoop owner,InstrumentMetadata metadata,NettyConfiguration config,
                             BinanceDepthDecoder decoder,MarketDataRouter.SnapshotSource source,LongSupplier clock) {
        this.owner=owner; this.metadata=metadata; this.config=config; this.decoder=decoder; this.source=source; this.clock=clock;
        strategy=new ShadowStrategyAdapter(config.hypotheticalInventory()); book=new L2OrderBook(config.maxLevels());
    }
    public void assertOwner(){if(!owner.inEventLoop())throw new IllegalStateException("Trading state mutation outside owner EventLoop");}
    private void state(State next){state=next;if(transitions.size()==16)transitions.removeFirst();transitions.addLast(next);if(next!=State.SYNCED)decision=null;}
    public void connected(){assertOwner(); connected=true; attempt=0; begin("connection bootstrap",false);}
    public void disconnected(){assertOwner(); connected=false; invalidate("connection lost");}
    private void invalidate(String why){generation++; if(retry!=null)retry.cancel(false);if(timeout!=null)timeout.cancel(false); retry=null; candidate=null; pending.clear();bufferBytes=0;reason=why;state(State.DESYNCHRONIZED);}
    private void begin(String why,boolean recovery){
        invalidate(why); if(recovery){recoveries++;state(State.RECOVERING);} state(State.BUFFERING);request();
    }
    private void request(){
        if(!connected||state==State.STOPPED||state==State.FAILED)return;
        if(++attempt>config.maxAttempts()){reason="snapshot retry exhaustion: "+reason;state(State.FAILED);return;}
        snapshots++; long id=++generation;state(State.SNAPSHOT_REQUESTED);
        timeout=owner.schedule(()->failed(id,"snapshot timeout"),config.requestTimeoutMillis(),TimeUnit.MILLISECONDS);
        try{source.request(metadata.symbol(),id,bytes->onOwner(()->snapshot(id,bytes)),failure->onOwner(()->failed(id,failure.toString())));}
        catch(RuntimeException failure){failed(id,failure.toString());}
    }
    private void onOwner(Runnable task){if(owner.inEventLoop())task.run();else owner.execute(task);}
    public void update(BinanceDepthDecoder.Update update){
        assertOwner(); if(!update.symbol().equals(metadata.symbol()))throw new IllegalArgumentException("symbol ownership");
        if(!connected||state==State.STOPPED||state==State.FAILED)return;
        received++;lastReceive=update.receivedNanos();exchangeMillis=update.exchangeMillis();
        if(state==State.SYNCED){
            if(update.last()<=last){duplicates++;return;}
            if(update.first()>last+1){gaps++;attempt=0;begin("sequence gap",true);buffer(update);return;}
            try{book.update(update.bids(),update.asks());last=update.last();lastFresh=update.receivedNanos();applied++;shadow();}
            catch(RuntimeException bad){invalid("book update: "+bad.getMessage());}
        }else{buffer(update);if(candidate!=null)scheduleReplay();}
    }
    private void buffer(BinanceDepthDecoder.Update update){
        if(pending.size()>=config.maxBufferedUpdates()||bufferBytes+update.wireBytes()>config.maxBufferedBytes()){
            invalid++;reason="bootstrap buffer overflow";generation++;candidate=null;pending.clear();bufferBytes=0;
            if(retry!=null)retry.cancel(false);state(State.FAILED);return;
        }
        pending.addLast(update);bufferBytes+=update.wireBytes();
    }
    public void snapshot(long id,byte[] bytes){
        assertOwner();if(id!=generation||!connected||state==State.STOPPED||state==State.FAILED)return;
        if(timeout!=null)timeout.cancel(false);
        try{
            var snapshot=decoder.snapshot(bytes,metadata);
            if(!pending.isEmpty()&&snapshot.last()<pending.getFirst().first()){failed(id,"snapshot too old");return;}
            candidate=new L2OrderBook(config.maxLevels());candidate.snapshot(snapshot.bids(),snapshot.asks());candidateLast=snapshot.last();bridged=false;
            timeout=owner.schedule(()->failed(id,"snapshot bridge timeout"),config.requestTimeoutMillis(),TimeUnit.MILLISECONDS);
            state(State.REPLAYING);scheduleReplay();
        }catch(RuntimeException bad){invalid++;failed(id,"invalid snapshot: "+bad.getMessage());}
    }
    private void scheduleReplay(){
        if(replayScheduled)return;replayScheduled=true;long id=generation;
        owner.execute(()->{replayScheduled=false;if(id==generation)replay();else if(candidate!=null)scheduleReplay();});
    }
    private void replay(){
        assertOwner();if(candidate==null||!connected)return;
        try{
            for(int n=0;n<64&&!pending.isEmpty();n++){
                var update=pending.removeFirst();bufferBytes-=update.wireBytes();
                if(update.last()<=candidateLast){duplicates++;continue;}
                if(update.first()>candidateLast+1){gaps++;candidate=null;reason="gap in buffered updates";retry();return;}
                candidate.update(update.bids(),update.asks());candidateLast=update.last();lastFresh=update.receivedNanos();bridged=true;applied++;
            }
            if(!pending.isEmpty()){scheduleReplay();return;}
            if(bridged){book=candidate;candidate=null;last=candidateLast;attempt=0;if(timeout!=null)timeout.cancel(false);reason="synchronized";state(State.SYNCED);shadow();}
        }catch(RuntimeException bad){failed(generation,"buffer replay: "+bad.getMessage());}
    }
    private void failed(long id,String why){
        assertOwner();if(id!=generation||!connected||state==State.STOPPED||state==State.FAILED)return;
        if(timeout!=null)timeout.cancel(false);
        reason=why;candidate=null;retry();
    }
    private void retry(){
        state(State.RECOVERING);generation++;
        if(attempt>=config.maxAttempts()){state(State.FAILED);reason="snapshot retry exhaustion: "+reason;return;}
        if(retry!=null)retry.cancel(false);
        long delay=Math.min(10000,config.retryMillis()*(1L<<Math.min(attempt-1,4)));
        retry=owner.schedule(this::request,delay,TimeUnit.MILLISECONDS);
    }
    public void invalid(String why){assertOwner();invalid++;if(!connected||state==State.FAILED||state==State.STOPPED)return;
        if(state==State.SYNCED){attempt=0;begin(why,true);}
        else if(state==State.RECOVERING&&retry!=null&&!retry.isDone())reason=why;
        else{pending.clear();bufferBytes=0;failed(generation,why);}}
    public void time(){assertOwner();if(state==State.SYNCED&&clock.getAsLong()-lastFresh>TimeUnit.MILLISECONDS.toNanos(config.staleMillis())){
        attempt=0;begin("stale feed",true);}}
    private void shadow(){
        if(book.bestBid().isEmpty()||book.bestAsk().isEmpty()){decision=null;return;}
        decision=strategy.evaluate(metadata,book.bestBid().orElseThrow(),book.bestAsk().orElseThrow(),lastFresh,Math.max(lastFresh,clock.getAsLong()));decisions++;
    }
    public void stop(){assertOwner();connected=false;invalidate(reason+"; shutdown");state(State.STOPPED);}
    public State state(){assertOwner();return state;}
    public L2OrderBook.View book(){assertOwner();return book.view();}
    /** Last advancing, successfully applied market event; duplicates cannot renew trading freshness. */
    public long freshNanos(){assertOwner();return Math.max(0,lastFresh);}
    public Status status(){
        assertOwner();long bid=book.bestBid().orElse(0),ask=book.bestAsk().orElse(0);
        boolean ready=state==State.SYNCED&&bid>0&&ask>0&&clock.getAsLong()-lastFresh<=TimeUnit.MILLISECONDS.toNanos(config.staleMillis());
        boolean fresh=ready&&clock.getAsLong()-lastFresh<=strategy.maxMarketAgeNanos();
        QuoteDecision visible=fresh?decision:null;
        return new Status(metadata.symbol(),state,generation,last,received,applied,snapshots,recoveries,gaps,invalid,duplicates,pending.size(),decisions,
                exchangeMillis,lastReceive<0?-1:Math.max(0,clock.getAsLong()-lastReceive),bid==0?"":metadata.priceText(bid),ask==0?"":metadata.priceText(ask),
                bid==0||ask==0?"":metadata.priceText(ask-bid),bid==0||ask==0?"":metadata.midText(bid,ask),
                visible==null?"":visible.bid().map(q->metadata.priceText(q.priceTicks())).orElse(""),
                visible==null?"":visible.ask().map(q->metadata.priceText(q.priceTicks())).orElse(""),
                !ready?"NOT_READY":!fresh?"STALE":visible==null?"NOT_READY":visible.reason().name(),strategy.hypotheticalInventory(),ready,reason,List.copyOf(transitions));
    }
}
