package org.hft.engine;

import io.netty.channel.*;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.util.concurrent.ScheduledFuture;
import org.hft.marketdata.*;
import org.hft.marketdata.binance.*;
import org.hft.orderbook.L2OrderBook;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/** New application runtime: network callbacks, synchronization and shadow strategy share ONE owner.
 * Existing queued simulator runtime remains an explicit separate offline scenario. */
@SuppressWarnings("deprecation") // NioEventLoopGroup(1) is the explicit LLT-025.1 contract.
public final class NettyTradingRuntime implements AutoCloseable {
    public enum State { STARTING,CONNECTING,SYNCHRONIZING,RUNNING,DEGRADED,RECOVERING,FAILED,STOPPING,STOPPED }
    public record Metrics(long receivedMessages,long messagesPerSecond,long unknownSymbols,long handlerCount,long handlerTotalNanos,long longestHandlerNanos,
                          long longestSchedulingLagNanos,long reconnectAttempts,long heapUsedBytes,List<Long> durationBuckets) {
        public Metrics { durationBuckets=List.copyOf(durationBuckets); }
    }
    public record Status(NettyConfiguration.Mode mode,State state,boolean connectionReady,List<InstrumentContext.Status> instruments,Metrics metrics,String reason){
        public Status{instruments=List.copyOf(instruments);}
    }
    public record Checkpoint(String label,Status status) { }
    public record Report(Status terminal,boolean synchronizedAtLeastOnce,boolean readyAtShutdown,boolean fixtureAssertions,boolean failed,
                         Map<String,L2OrderBook.View> books,List<Checkpoint> checkpoints){
        public Report{books=Map.copyOf(books);checkpoints=List.copyOf(checkpoints);}
    }
    private final NettyConfiguration config;
    private final NioEventLoopGroup group=new NioEventLoopGroup(1,(ThreadFactory)r->new Thread(r,"netty-trading-owner"));
    private final EventLoop owner=group.next();
    private final CompletableFuture<Report> completion=new CompletableFuture<>();
    private final FixtureReplay fixtures;
    private final BinanceNetworkClient network;
    private MarketDataRouter router;
    private ScheduledFuture<?> tick,duration,metadataRetry;
    private State state=State.STARTING;
    private boolean connected,stopping,readySeen,fixtureAssertions;
    private String reason="startup";
    private long received,count,total,max,lag,expectedTick;
    private long rateTime,rateCount,rate;
    private int metadataAttempts;
    private final long[] buckets=new long[8];
    private final List<Checkpoint> checkpoints=new ArrayList<>();
    private boolean started;
    private volatile Status latest;
    private final long origin=System.nanoTime();

    public NettyTradingRuntime(NettyConfiguration config)throws Exception{
        this.config=config;
        // Fixture files and SSL trust configuration load outside owner callbacks.
        fixtures=config.mode()==NettyConfiguration.Mode.FIXTURE_REPLAY?new FixtureReplay(config):null;
        network=fixtures==null?new BinanceNetworkClient(owner,config,this::connected,this::disconnected,this::frame,this::networkFailure):null;
        latest=new Status(config.mode(),state,false,List.of(),new Metrics(0,0,0,0,0,0,0,0,0,List.of()),reason);
    }
    public void start(){owner.execute(()->{
        if(stopping||started)return;started=true;
        if(fixtures!=null){
            try{
                connected=true;state=State.SYNCHRONIZING;installMetadata(fixtures.metadata(),fixtures);
                fixtures.run(owner,router,this::frame,label->{publish();if(checkpoints.size()<8)checkpoints.add(new Checkpoint(label,latest));},
                        ()->{fixtureAssertions=true;publish();requestStop();},this::fail);
            }catch(Throwable bad){fail(bad);}
        }else{state=State.CONNECTING;metadata();}
        if(!stopping){
            expectedTick=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(100);
            tick=owner.scheduleAtFixedRate(()->{
                long now=System.nanoTime();lag=Math.max(lag,Math.max(0,now-expectedTick));expectedTick=now+TimeUnit.MILLISECONDS.toNanos(100);
                if(router!=null)router.time();publish();
            },100,100,TimeUnit.MILLISECONDS);
            if(config.durationSeconds()>0)duration=owner.schedule(this::stop0,config.durationSeconds(),TimeUnit.SECONDS);
            publish();
        }
    });}
    private long now(){return Math.max(0,System.nanoTime()-origin);}
    private void installMetadata(byte[] bytes,MarketDataRouter.SnapshotSource snapshots){
        var metadata=new BinanceDepthDecoder(config.maxHttpBytes()).metadata(bytes,config.symbols());
        router=new MarketDataRouter(owner,metadata,config,snapshots,this::now);
    }
    private void connected(){if(stopping)return;connected=true;state=State.SYNCHRONIZING;reason="WebSocket connected";
        router.connected();publish();}
    private void metadata(){
        if(stopping)return;
        if(++metadataAttempts>config.maxAttempts()){fail(new IllegalStateException("exchangeInfo retry exhaustion"));return;}
        network.metadata(bytes->{
            if(stopping)return;
            try{installMetadata(bytes,network::snapshot);network.connect();publish();}
            catch(Throwable invalid){metadataFailed(invalid);}
        },this::metadataFailed);
    }
    private void metadataFailed(Throwable bad){
        reason="exchangeInfo: "+bad;state=State.DEGRADED;
        metadataRetry=owner.schedule(this::metadata,Math.min(10000,config.retryMillis()*(1L<<Math.min(metadataAttempts-1,4))),TimeUnit.MILLISECONDS);publish();
    }
    private void disconnected(){connected=false;if(router!=null)router.disconnected();
        if(metadataRetry!=null)metadataRetry.cancel(false);if(!stopping){state=State.RECOVERING;reason="WebSocket disconnected";publish();}}
    private void networkFailure(String message){if(stopping)return;reason=message;if(message.contains("retry exhaustion")){state=State.FAILED;}publish();}
    private void frame(byte[] bytes){
        if(stopping)return;
        long started=System.nanoTime();received++;
        try{
            if(router!=null)router.frame(bytes); // Before metadata is available, bootstrap has not begun; WS stays connected.
        }finally{
            long nanos=System.nanoTime()-started;count++;total+=nanos;max=Math.max(max,nanos);
            long threshold=1000;int at=0;while(at<7&&nanos>threshold){at++;threshold*=10;}buckets[at]++;
        }
    }
    private void fail(Throwable bad){reason=bad.toString();state=State.FAILED;publish();stop0();}
    private void publish(){
        long elapsed=now()-rateTime;
        if(elapsed>=TimeUnit.SECONDS.toNanos(1)){rate=(received-rateCount)*TimeUnit.SECONDS.toNanos(1)/elapsed;rateCount=received;rateTime=now();}
        var instruments=router==null?List.<InstrumentContext.Status>of():router.status();
        if(!stopping&&state!=State.FAILED&&connected&&router!=null){
            if(instruments.stream().allMatch(InstrumentContext.Status::bookReady)){state=State.RUNNING;readySeen=true;}
            else if(instruments.stream().anyMatch(s->s.state()==InstrumentContext.State.FAILED))state=State.DEGRADED;
            else state=readySeen?State.RECOVERING:State.SYNCHRONIZING;
        }
        var histogram=new ArrayList<Long>();for(long value:buckets)histogram.add(value);
        latest=new Status(config.mode(),state,connected,instruments,new Metrics(received,rate,router==null?0:router.unknownSymbols(),count,total,max,lag,
                network==null?0:network.reconnects(),Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory(),histogram),
                network==null?reason:reason+" | "+network.diagnostics());
    }
    public Status status(){return latest;}
    public CompletableFuture<Report> completion(){return completion.copy();}
    public void requestStop(){if(!group.isShuttingDown())owner.execute(this::stop0);}
    private void stop0(){
        if(stopping)return;boolean failed=state==State.FAILED;
        boolean readyAtShutdown=router!=null&&router.status().stream().allMatch(InstrumentContext.Status::bookReady);
        stopping=true;state=State.STOPPING;
        if(tick!=null)tick.cancel(false);if(duration!=null)duration.cancel(false);if(metadataRetry!=null)metadataRetry.cancel(false);
        if(network!=null)network.close();
        var books=new LinkedHashMap<String,L2OrderBook.View>();
        if(router!=null){for(String symbol:config.symbols())books.put(symbol,router.context(symbol).book());router.stop();}
        connected=false;state=State.STOPPED;publish();var report=new Report(latest,readySeen,readyAtShutdown,fixtureAssertions,failed,books,checkpoints);
        group.shutdownGracefully(0,config.shutdownMillis(),TimeUnit.MILLISECONDS).addListener(done->{
            if(done.isSuccess())completion.complete(report);else completion.completeExceptionally(done.cause());
        });
    }
    public Report await(Duration timeout)throws Exception{
        if(owner.inEventLoop())throw new IllegalStateException("blocking await inside EventLoop");
        return completion.get(timeout.toMillis(),TimeUnit.MILLISECONDS);
    }
    public void close()throws Exception{if(owner.inEventLoop())throw new IllegalStateException("blocking close inside EventLoop");requestStop();await(Duration.ofMillis(config.shutdownMillis()+2000));}
}
