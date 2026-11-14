package org.hft.marketdata;

import io.netty.channel.*;
import io.netty.channel.nio.NioEventLoopGroup;
import org.hft.engine.*;
import org.hft.marketdata.binance.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
@SuppressWarnings("deprecation")
class DepthSynchronizationTest {
    static final class Harness implements AutoCloseable {
        record Request(String symbol,long generation,Consumer<byte[]> success,Consumer<Throwable> error) { }
        final NettyConfiguration config;
        final FixtureReplay fixture;
        final EventLoopGroup group=new NioEventLoopGroup(1);
        final EventLoop owner=group.next();
        final AtomicLong time=new AtomicLong(1000);
        final List<Request> requests=new ArrayList<>();
        final MarketDataRouter router;
        Harness(int buffer,int attempts,long timeout)throws Exception{
            var d=NettyConfiguration.load(new String[0]);
            config=new NettyConfiguration(d.mode(),d.symbols(),d.snapshotLimit(),d.maxFrameBytes(),d.maxHttpBytes(),buffer,8388608,20000,attempts,timeout,10,3000,100,1000,0,0);
            fixture=new FixtureReplay(config);var decoder=new BinanceDepthDecoder(d.maxFrameBytes());
            router=new MarketDataRouter(owner,decoder.metadata(fixture.metadata(),d.symbols()),config,
                    (s,g,ok,bad)->requests.add(new Request(s,g,ok,bad)),time::get);
            call(()->{router.connected();return null;});
        }
        <T>T call(Callable<T> task)throws Exception{return owner.submit(task).get(3,TimeUnit.SECONDS);}
        void frame(String s,String stage)throws Exception{call(()->{router.frame(fixture.bytes(s,stage));return null;});}
        Request last(String symbol)throws Exception{return call(()->requests.stream().filter(r->r.symbol().equals(symbol)).reduce((a,b)->b).orElseThrow());}
        void snapshot(String s,String stage)throws Exception{last(s).success().accept(fixture.bytes(s,stage));call(()->null);}
        InstrumentContext.Status status(String s)throws Exception{return call(()->router.context(s).status());}
        void allSynced()throws Exception{for(String s:config.symbols())frame(s,"initial");for(String s:config.symbols())snapshot(s,"snapshot");await(()->router.status().stream().allMatch(v->v.state()==InstrumentContext.State.SYNCED));}
        void await(BooleanSupplier onOwner)throws Exception{
            var done=new CompletableFuture<Void>();
            owner.execute(new Runnable(){int attempts;public void run(){try{if(onOwner.getAsBoolean())done.complete(null);else if(attempts++>300)done.completeExceptionally(new AssertionError("state deadline"));else owner.schedule(this,5,TimeUnit.MILLISECONDS);}catch(Throwable e){done.completeExceptionally(e);}}});
            done.get(3,TimeUnit.SECONDS);
        }
        public void close()throws Exception{call(()->{router.stop();return null;});group.shutdownGracefully(0,1,TimeUnit.SECONDS).sync();}
    }
    @Test void ownerRejectsForeignMutationAndAllSymbolsShareOwner()throws Exception{
        try(var h=new Harness(100,3,1000)){
            var context=h.call(()->h.router.context("BTCUSDT"));assertThrows(IllegalStateException.class,context::connected);
            assertThrows(IllegalStateException.class,()->h.router.frame(h.fixture.bytes("BTCUSDT","initial")));
            var ids=new HashSet<Long>();for(String s:h.config.symbols())ids.add(h.call(()->{h.router.context(s).status();return Thread.currentThread().threadId();}));
            assertEquals(1,ids.size());assertNotEquals(Thread.currentThread().threadId(),ids.iterator().next());
        }
    }
    @Test void normalOldDuplicateAndOverlapUpdatesPreserveIndependentBooks()throws Exception{
        try(var h=new Harness(100,3,1000)){h.allSynced();var eth=h.call(()->h.router.context("ETHUSDT").book());
            h.frame("BTCUSDT","initial");assertEquals(1,h.status("BTCUSDT").duplicates());assertEquals(101,h.status("BTCUSDT").lastUpdateId());
            h.frame("BTCUSDT","update");assertEquals(102,h.status("BTCUSDT").lastUpdateId());assertEquals(eth,h.call(()->h.router.context("ETHUSDT").book()));
            h.frame("BTCUSDT","initial");assertEquals(102,h.status("BTCUSDT").lastUpdateId());assertEquals(2,h.status("BTCUSDT").duplicates());
            var bytes=new String(h.fixture.bytes("BTCUSDT","update"),java.nio.charset.StandardCharsets.UTF_8).replace("\"U\":102","\"U\":101").replace("\"u\":102","\"u\":103");
            h.call(()->{h.router.frame(bytes.getBytes(java.nio.charset.StandardCharsets.UTF_8));return null;});assertEquals(103,h.status("BTCUSDT").lastUpdateId());
        }
    }
    @Test void btcGapClosesShadowGateAndRecoversWithoutStoppingPeers()throws Exception{
        try(var h=new Harness(100,3,1000)){h.allSynced();h.frame("BTCUSDT","gap");
            assertEquals(1,h.status("BTCUSDT").sequenceGaps());assertTrue(h.status("BTCUSDT").shadowBid().isEmpty());assertEquals(InstrumentContext.State.SYNCED,h.status("ETHUSDT").state());
            h.snapshot("BTCUSDT","recovery");h.frame("BTCUSDT","bridge");h.await(()->h.router.context("BTCUSDT").state()==InstrumentContext.State.SYNCED);
            assertEquals(106,h.status("BTCUSDT").lastUpdateId());assertFalse(h.status("BTCUSDT").shadowBid().isEmpty());assertEquals(0,h.status("BTCUSDT").hypotheticalInventory());
        }
    }
    @Test void oldSnapshotRetriesAndLateGenerationIsIgnored()throws Exception{
        try(var h=new Harness(100,3,1000)){
            h.frame("BTCUSDT","gap");var old=h.last("BTCUSDT");old.success().accept(h.fixture.bytes("BTCUSDT","snapshot"));
            h.await(()->h.router.context("BTCUSDT").status().snapshotAttempts()>=2);
            old.success().accept(h.fixture.bytes("BTCUSDT","recovery"));assertNotEquals(InstrumentContext.State.SYNCED,h.status("BTCUSDT").state());
            h.snapshot("BTCUSDT","recovery");h.frame("BTCUSDT","bridge");h.await(()->h.router.context("BTCUSDT").state()==InstrumentContext.State.SYNCED);
        }
    }
    @Test void disconnectInvalidatesAllAndReconnectRequiresNewBootstrap()throws Exception{
        try(var h=new Harness(100,3,1000)){h.allSynced();var before=h.last("BTCUSDT");h.call(()->{h.router.disconnected();return null;});
            for(String s:h.config.symbols()){assertNotEquals(InstrumentContext.State.SYNCED,h.status(s).state());assertTrue(h.status(s).shadowBid().isEmpty());}
            h.call(()->{h.router.connected();return null;});before.success().accept(h.fixture.bytes("BTCUSDT","snapshot"));h.allSynced();
            assertEquals(InstrumentContext.State.SYNCED,h.status("SOLUSDT").state());
        }
    }
    @Test void boundedBufferOverflowFailsExplicitly()throws Exception{
        try(var h=new Harness(1,2,1000)){h.frame("BTCUSDT","initial");h.frame("BTCUSDT","update");
            assertEquals(InstrumentContext.State.FAILED,h.status("BTCUSDT").state());assertTrue(h.status("BTCUSDT").reason().contains("overflow"));assertTrue(h.status("BTCUSDT").buffered()<=1);
        }
    }
    @Test void snapshotTimeoutHasBoundedRetryExhaustion()throws Exception{
        try(var h=new Harness(10,2,100)){h.await(()->h.router.context("BTCUSDT").state()==InstrumentContext.State.FAILED);
            assertEquals(2,h.status("BTCUSDT").snapshotAttempts());assertTrue(h.status("BTCUSDT").shadowBid().isEmpty());
        }
    }
    @Test void unknownSymbolCannotDamageContextsAndInvalidKnownSymbolCannotQuote()throws Exception{
        try(var h=new Harness(100,3,1000)){h.allSynced();var before=h.call(h.router::status);
            String raw=new String(h.fixture.bytes("BTCUSDT","initial"),java.nio.charset.StandardCharsets.UTF_8);
            h.call(()->{h.router.frame(raw.replace("BTCUSDT","OTHER").replace("btcusdt","other").getBytes(java.nio.charset.StandardCharsets.UTF_8));return null;});
            assertEquals(1,h.call(h.router::unknownSymbols));assertEquals(before.stream().map(InstrumentContext.Status::lastUpdateId).toList(),h.call(h.router::status).stream().map(InstrumentContext.Status::lastUpdateId).toList());
            h.call(()->{h.router.frame(raw.replace("btcusdt@depth@100ms","ethusdt@depth@100ms").getBytes(java.nio.charset.StandardCharsets.UTF_8));return null;});
            assertTrue(h.status("BTCUSDT").shadowBid().isEmpty());assertEquals(InstrumentContext.State.SYNCED,h.status("ETHUSDT").state());
        }
    }
    @Test void staleFeedClearsShadowWithoutChangingHypotheticalInventory()throws Exception{
        try(var h=new Harness(100,3,1000)){h.allSynced();h.time.addAndGet(TimeUnit.SECONDS.toNanos(4));h.call(()->{h.router.time();return null;});
            for(String s:h.config.symbols()){assertTrue(h.status(s).shadowBid().isEmpty());assertEquals(0,h.status(s).hypotheticalInventory());}
        }
    }
    @Test void duplicateTrafficCannotRefreshStaleStrategyMarket()throws Exception{
        try(var h=new Harness(100,3,1000)){h.allSynced();h.time.addAndGet(TimeUnit.SECONDS.toNanos(4));h.frame("BTCUSDT","initial");
            h.call(()->{h.router.time();return null;});assertFalse(h.status("BTCUSDT").bookReady());assertTrue(h.status("BTCUSDT").shadowBid().isEmpty());
        }
    }
    @Test void staleShadowIsSuppressedEvenBeforePeriodicFreshnessTaskRuns()throws Exception{
        try(var h=new Harness(100,3,1000)){h.allSynced();h.time.addAndGet(TimeUnit.SECONDS.toNanos(2));
            assertTrue(h.status("BTCUSDT").bookReady());assertEquals("STALE",h.status("BTCUSDT").shadowReason());assertTrue(h.status("BTCUSDT").shadowBid().isEmpty());
            h.time.addAndGet(TimeUnit.SECONDS.toNanos(2));assertFalse(h.status("BTCUSDT").bookReady());assertEquals("NOT_READY",h.status("BTCUSDT").shadowReason());
        }
    }
    @Test void invalidMessageBeforeReplayCommitInvalidatesCandidate()throws Exception{
        try(var h=new Harness(100,3,1000)){
            h.frame("BTCUSDT","initial");var request=h.last("BTCUSDT");
            h.call(()->{request.success().accept(h.fixture.bytes("BTCUSDT","snapshot"));h.router.context("BTCUSDT").invalid("bad frame during replay");return null;});
            assertFalse(h.status("BTCUSDT").bookReady());assertTrue(h.status("BTCUSDT").shadowBid().isEmpty());
            assertNotEquals(InstrumentContext.State.SYNCED,h.status("BTCUSDT").state());
        }
    }
    @Test void missingBridgeHasBoundedRetryEvenAfterSuccessfulSnapshot()throws Exception{
        try(var h=new Harness(100,2,100)){
            h.snapshot("BTCUSDT","snapshot");h.await(()->h.router.context("BTCUSDT").state()==InstrumentContext.State.FAILED);
            assertEquals(2,h.status("BTCUSDT").snapshotAttempts());assertFalse(h.status("BTCUSDT").bookReady());
        }
    }
    @Test void replayYieldsToOtherOwnerTasksBetweenBoundedBatches()throws Exception{
        try(var h=new Harness(200,3,1000)){
            h.frame("BTCUSDT","initial");var request=h.last("BTCUSDT");var observed=new CompletableFuture<InstrumentContext.State>();
            h.call(()->{
                String template=new String(h.fixture.bytes("BTCUSDT","update"),java.nio.charset.StandardCharsets.UTF_8);
                for(int sequence=102;sequence<=200;sequence++){
                    String frame=template.replace("\"U\":102","\"U\":"+sequence).replace("\"u\":102","\"u\":"+sequence);
                    h.router.frame(frame.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
                request.success().accept(h.fixture.bytes("BTCUSDT","snapshot"));
                h.owner.execute(()->observed.complete(h.router.context("BTCUSDT").state()));return null;
            });
            assertEquals(InstrumentContext.State.REPLAYING,observed.get(2,TimeUnit.SECONDS));h.await(()->h.router.context("BTCUSDT").state()==InstrumentContext.State.SYNCED);
            assertEquals(200,h.status("BTCUSDT").lastUpdateId());
        }
    }
    @Test void invalidSnapshotDoesNotPublishPartiallyReconstructedBook()throws Exception{
        try(var h=new Harness(100,3,1000)){h.allSynced();var before=h.call(()->h.router.context("BTCUSDT").book());h.frame("BTCUSDT","gap");
            h.last("BTCUSDT").success().accept("{".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            assertFalse(h.status("BTCUSDT").bookReady());assertEquals(before,h.call(()->h.router.context("BTCUSDT").book()));assertEquals(1,h.status("BTCUSDT").invalidMessages());
        }
    }
}
