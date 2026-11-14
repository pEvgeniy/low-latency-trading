package org.hft.marketdata.bybit;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.netty.channel.*;
import io.netty.channel.nio.NioEventLoopGroup;
import org.hft.engine.*;
import org.hft.marketdata.*;
import org.junit.jupiter.api.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
@SuppressWarnings("deprecation")
class BybitMarketDataAdapterTest {
    static final class Harness implements AutoCloseable {
        record Request(String symbol,long generation,Consumer<BybitMarketDataAdapter.Bootstrap> success,Consumer<Throwable> error) { }
        final EventLoopGroup group = new NioEventLoopGroup(1);
        final EventLoop owner = group.next();
        final AtomicLong clock = new AtomicLong(1000);
        final ObjectMapper json = new ObjectMapper();
        final JsonNode fixture;
        final List<Request> requests = new ArrayList<>();
        final BybitMarketDataAdapter adapter;
        final ApplicationConfiguration config;
        Harness() throws Exception { this(100,1000,3); }
        Harness(int buffer,long timeout,int attempts) throws Exception {
            var c = ApplicationConfiguration.load(new String[]{"--venue=bybit-spot","--symbols=BTCUSDT,ETHUSDT"});
            var n = c.network();
            var net = new NettyConfiguration(n.mode(),n.symbols(),n.snapshotLimit(),n.maxFrameBytes(),n.maxHttpBytes(),buffer,n.maxBufferedBytes(),n.maxLevels(),attempts,timeout,10,n.staleMillis(),n.statusMillis(),n.shutdownMillis(),0,0);
            config = new ApplicationConfiguration(c.venue(),c.mode(),c.symbols(),c.initialCash(),c.quantityUnits(),c.strategyParameters(),c.matchingPolicy(),c.maxOrders(),net);
            try(var input=getClass().getResourceAsStream("/fixtures/bybit-depth.json")) { fixture=json.readTree(input); }
            var products=new LinkedHashMap<String,byte[]>();
            for(String symbol:c.symbols()) products.put(symbol,json.writeValueAsBytes(fixture.get(symbol).get("metadata")));
            adapter=new BybitMarketDataAdapter(owner,config,clock::get,products,(s,g,ok,bad)->requests.add(new Request(s,g,ok,bad)));
            call(()->{adapter.start();return null;});
        }
        <T>T call(Callable<T> action) throws Exception { return owner.submit(action).get(3,TimeUnit.SECONDS); }
        void frame(JsonNode root) throws Exception { byte[] bytes=json.writeValueAsBytes(root);call(()->{adapter.acceptFrame(bytes);return null;}); }
        void frame(String symbol,String stage) throws Exception { frame(fixture.get(symbol).get(stage)); }
        ObjectNode delta(long u,long seq) { var n=fixture.get("BTCUSDT").get("initial").deepCopy();((ObjectNode)n.get("data")).put("u",u).put("seq",seq);return (ObjectNode)n; }
        Request request(String symbol,int index) throws Exception { return call(()->requests.stream().filter(r->r.symbol().equals(symbol)).toList().get(index)); }
        void snapshot(String symbol,int request,JsonNode body,InstrumentMetadata metadata) throws Exception {
            byte[] bytes=json.writeValueAsBytes(body);var r=request(symbol,request);call(()->{r.success().accept(new BybitMarketDataAdapter.Bootstrap(metadata,bytes));return null;});turns();
        }
        InstrumentMetadata metadata(String symbol) { return new BybitDecoder(1<<20).metadata(bytes(fixture.get(symbol).get("metadata")),symbol); }
        byte[] bytes(JsonNode root) { try{return json.writeValueAsBytes(root);}catch(Exception e){throw new AssertionError(e);} }
        void snapshot(String symbol,int request,String stage) throws Exception { snapshot(symbol,request,fixture.get(symbol).get(stage),metadata(symbol)); }
        void sync() throws Exception { for(String s:config.symbols())frame(s,"initial");for(String s:config.symbols())snapshot(s,0,"snapshot"); }
        void turns() throws Exception { for(int i=0;i<8;i++)call(()->null); }
        MarketDataAdapter.View view(String symbol) throws Exception { return call(()->adapter.views().get(symbol)); }
        void await(BooleanSupplier condition) throws Exception {
            var done=new CompletableFuture<Void>();owner.execute(new Runnable(){int checks;public void run(){try{if(condition.getAsBoolean())done.complete(null);else if(checks++>300)done.completeExceptionally(new AssertionError("state deadline"));else owner.schedule(this,5,TimeUnit.MILLISECONDS);}catch(Throwable e){done.completeExceptionally(e);}}});done.get(3,TimeUnit.SECONDS);
        }
        public void close() throws Exception { try{call(()->{adapter.close();return null;});}finally{group.shutdownGracefully(0,1,TimeUnit.SECONDS).sync();} }
    }

    @Test void exactSnapshotAnchorAndNonConsecutiveCrossSequenceAreSupported() throws Exception { try(var h=new Harness()) {
        assertTrue(h.call(()->h.requests.isEmpty()));h.sync();assertTrue(h.view("BTCUSDT").ready());
        h.frame(h.delta(102,9000));assertEquals(102,h.view("BTCUSDT").sequence());assertTrue(h.view("BTCUSDT").ready());
    }}
    @Test void gapRecoveryAndLateGenerationDoNotDamageOtherInstrument() throws Exception { try(var h=new Harness()) {
        h.sync();var peer=h.view("ETHUSDT");h.frame("BTCUSDT","gap");assertFalse(h.view("BTCUSDT").ready());assertEquals(peer,h.view("ETHUSDT"));
        h.snapshot("BTCUSDT",0,"snapshot");assertFalse(h.view("BTCUSDT").ready());h.snapshot("BTCUSDT",1,"recovery");h.frame("BTCUSDT","bridge");h.turns();assertTrue(h.view("BTCUSDT").ready());assertEquals(106,h.view("BTCUSDT").sequence());
    }}
    @Test void futureSnapshotWaitsForExactPairInsteadOfSkippingToActive() throws Exception { try(var h=new Harness()) {
        h.frame("BTCUSDT","initial");var body=h.fixture.get("BTCUSDT").get("snapshot").deepCopy();((ObjectNode)body.get("result")).put("u",103).put("seq",1020);
        h.snapshot("BTCUSDT",0,body,h.metadata("BTCUSDT"));assertFalse(h.view("BTCUSDT").ready());
        h.frame(h.delta(102,1010));h.frame(h.delta(103,1020));h.turns();assertTrue(h.view("BTCUSDT").ready());assertEquals(103,h.view("BTCUSDT").sequence());
    }}
    @Test void equalSequenceWithWrongUpdateIdRejectsSnapshot() throws Exception { try(var h=new Harness()) {
        h.frame("BTCUSDT","initial");var body=h.fixture.get("BTCUSDT").get("snapshot").deepCopy();((ObjectNode)body.get("result")).put("u",999);
        h.snapshot("BTCUSDT",0,body,h.metadata("BTCUSDT"));assertFalse(h.view("BTCUSDT").ready());assertTrue(h.view("BTCUSDT").state().contains("anchor"));
    }}
    @Test void serviceResetCanRefreshPriceScaleBeforeRebootstrap() throws Exception { try(var h=new Harness()) {
        h.sync();h.frame(h.delta(1,10));assertFalse(h.view("BTCUSDT").ready());
        var body=h.fixture.get("BTCUSDT").get("recovery").deepCopy();((ObjectNode)body.get("result")).put("u",1).put("seq",10);
        var changed=new InstrumentMetadata("BTCUSDT",new BigDecimal("0.1"),new BigDecimal("0.000001"));
        h.snapshot("BTCUSDT",1,body,changed);assertTrue(h.view("BTCUSDT").ready());assertEquals(changed,h.view("BTCUSDT").metadata());assertEquals(990,h.view("BTCUSDT").levels().bids().getFirst().priceTicks());
    }}
    @Test void duplicateAndOlderTrafficNeverRenewFreshness() throws Exception { try(var h=new Harness()) {
        h.sync();var original=h.view("BTCUSDT");h.clock.set(4_000_000_000L);h.frame("BTCUSDT","initial");h.frame(h.delta(102,900));
        assertEquals(original.receivedNanos(),h.view("BTCUSDT").receivedNanos());assertFalse(h.view("BTCUSDT").ready());
    }}
    @Test void deltaSetAndZeroDeletePreserveUnchangedOtherSide() throws Exception { try(var h=new Harness()) {
        h.sync();var event=h.delta(102,1010);var bids=((ObjectNode)event.get("data")).putArray("b");bids.addArray().add("100.00").add("0");bids.addArray().add("99.00").add("2.0");
        var asks=h.view("BTCUSDT").levels().asks();h.frame(event);assertEquals(9900,h.view("BTCUSDT").levels().bids().getFirst().priceTicks());assertEquals(2000000,h.view("BTCUSDT").levels().bids().getFirst().quantity());assertEquals(asks,h.view("BTCUSDT").levels().asks());
    }}
    @Test void invalidCrossedDeltaIsAtomicAndClosesReadiness() throws Exception { try(var h=new Harness()) {
        h.sync();var before=h.view("BTCUSDT").levels();var event=h.delta(102,1010);((ObjectNode)event.get("data")).putArray("b").addArray().add("101.00").add("1");h.frame(event);
        assertFalse(h.view("BTCUSDT").ready());assertEquals(before,h.view("BTCUSDT").levels());
    }}
    @Test void boundedBufferOverflowCannotBecomeSyncedFromLateSnapshot() throws Exception { try(var h=new Harness(1,1000,2)) {
        h.frame("BTCUSDT","initial");h.frame(h.delta(102,1010));assertTrue(h.view("BTCUSDT").state().startsWith("FAILED"));h.snapshot("BTCUSDT",0,"snapshot");assertFalse(h.view("BTCUSDT").ready());
    }}
    @Test void bootstrapTimeoutAndMissingFirstDeltaHaveBoundedFailure() throws Exception { try(var h=new Harness(100,100,2)) {
        h.frame("BTCUSDT","initial");h.await(()->h.adapter.views().values().stream().allMatch(v->v.state().startsWith("FAILED")));assertEquals(2,h.call(()->h.requests.size()));
    }}
    @Test void ownerEnforcementAndSubscriptionRejectAreFailClosed() throws Exception { try(var h=new Harness()) {
        assertThrows(IllegalStateException.class,()->h.adapter.acceptFrame(new byte[0]));h.sync();h.frame(h.json.createObjectNode().put("op","subscribe").put("success",false));assertTrue(h.call(h.adapter::failed));assertFalse(h.view("BTCUSDT").ready());
    }}
    @Test void malformedNumericPrecisionAndTopicMismatchCannotMutateBook() throws Exception { try(var h=new Harness()) {
        h.sync();var before=h.view("BTCUSDT").levels();var bad=h.delta(102,1010);((ObjectNode)bad.get("data")).putArray("a").addArray().add("100.101").add("1");h.frame(bad);assertFalse(h.view("BTCUSDT").ready());assertEquals(before,h.view("BTCUSDT").levels());
        h.frame(h.delta(103,1020).put("topic","orderbook.full.ETHUSDT"));assertFalse(h.view("BTCUSDT").ready());
    }}
    @Test void strictMetadataAndJsonBoundariesRejectWrongProductAndDuplicateFields() throws Exception {
        try(var h=new Harness()) {
            var decoder=new BybitDecoder(1<<20);var metadata=h.bytes(h.fixture.get("BTCUSDT").get("metadata"));
            assertThrows(IllegalArgumentException.class,()->decoder.metadata(metadata,"ETHUSDT"));
            assertThrows(IllegalArgumentException.class,()->decoder.parse("{\"x\":1,\"x\":2}".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            assertThrows(IllegalArgumentException.class,()->decoder.parse("{}{}".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        }
    }
    @Test void protocolContainsOnlyPublicSpotRoutesAndHeartbeat() throws Exception {
        var p=new BybitProtocol();assertEquals("/v5/public/spot",p.websocketPath(List.of("BTCUSDT")));
        var json=new ObjectMapper().readTree(p.subscription(List.of("BTCUSDT","ETHUSDT")));assertEquals(2,json.get("args").size());assertFalse(json.has("auth"));
        assertEquals("{\"op\":\"ping\"}",p.heartbeat());assertEquals(20000,p.heartbeatMillis());
        assertTrue(p.snapshotPath("BTCUSDT",1000).startsWith("/v5/market/full_orderbook?category=spot"));
        assertThrows(IllegalArgumentException.class,()->ApplicationConfiguration.load(new String[]{"--venue=bybit-spot","--symbols=BTC-USD"}));
    }
}
