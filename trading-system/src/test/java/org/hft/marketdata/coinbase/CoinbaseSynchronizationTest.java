package org.hft.marketdata.coinbase;

import com.fasterxml.jackson.databind.*;
import io.netty.channel.*;
import io.netty.channel.nio.NioEventLoopGroup;
import org.hft.engine.*;
import org.hft.marketdata.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
@SuppressWarnings("deprecation")
class CoinbaseSynchronizationTest {
    static class Harness implements AutoCloseable {
        final EventLoopGroup group=new NioEventLoopGroup(1);
        final EventLoop owner=group.next();
        final AtomicLong time=new AtomicLong(1000);
        final ObjectMapper json=new ObjectMapper();
        final JsonNode fixture;
        final ApplicationConfiguration config=ApplicationConfiguration.load(new String[0]);
        final Map<String,List<Consumer<byte[]>>> requests=new HashMap<>();
        final CoinbaseMarketDataAdapter adapter;
        Harness()throws Exception{
            try(var in=getClass().getResourceAsStream("/fixtures/coinbase-l3.json")){fixture=json.readTree(in);}
            adapter=new CoinbaseMarketDataAdapter(owner,config,time::get,json.writeValueAsBytes(fixture.get("products")),(s,g,ok,bad)->requests.computeIfAbsent(s,k->new ArrayList<>()).add(ok));
            call(()->{adapter.start();return null;});
        }
        <T>T call(Callable<T> action)throws Exception{return owner.submit(action).get(3,TimeUnit.SECONDS);}
        void frame(String s,String stage)throws Exception{frame(fixture.get(s).get(stage));}
        void frame(JsonNode e)throws Exception{byte[] b=json.writeValueAsBytes(e);call(()->{adapter.acceptFrame(b);return null;});}
        void snapshot(String s,int request,String stage)throws Exception{byte[] b=json.writeValueAsBytes(fixture.get(s).get(stage));call(()->{requests.get(s).get(request).accept(b);return null;});turns();}
        void turns()throws Exception{for(int i=0;i<8;i++)call(()->null);}
        void sync()throws Exception{for(String s:config.symbols())frame(s,"initial");for(String s:config.symbols())snapshot(s,0,"snapshot");}
        MarketDataAdapter.View view(String s)throws Exception{return call(()->adapter.views().get(s));}
        public void close()throws Exception{call(()->{adapter.close();return null;});group.shutdownGracefully(0,1,TimeUnit.SECONDS).sync();}
    }
    @Test void bufferedSnapshotReplayAndDuplicateSequenceAreExact()throws Exception{try(var h=new Harness()){
        h.sync();var before=h.view("BTC-USD");assertTrue(before.ready());assertEquals(101,before.sequence());h.frame("BTC-USD","initial");assertEquals(before,h.view("BTC-USD"));
    }}
    @Test void gapRecoveryIsLocalAndLateSnapshotCannotResurrectOldGeneration()throws Exception{try(var h=new Harness()){
        h.sync();var peer=h.view("ETH-USD");h.frame("BTC-USD","gap");assertFalse(h.view("BTC-USD").ready());assertEquals(peer,h.view("ETH-USD"));
        h.snapshot("BTC-USD",0,"snapshot");assertFalse(h.view("BTC-USD").ready());h.snapshot("BTC-USD",1,"recovery");h.frame("BTC-USD","bridge");h.turns();assertTrue(h.view("BTC-USD").ready());assertEquals(106,h.view("BTC-USD").sequence());
    }}
    @Test void duplicateTrafficDoesNotExtendFreshnessAndOwnerIsEnforced()throws Exception{try(var h=new Harness()){
        h.sync();assertThrows(IllegalStateException.class,()->h.adapter.acceptFrame(new byte[0]));h.time.set(4_000_000_000L);h.frame("BTC-USD","initial");assertFalse(h.view("BTC-USD").ready());
    }}
    @Test void fullMatchUsesMakerOrderButDoesNotCreateAnOwnExecution()throws Exception{try(var h=new Harness()){
        h.sync();var e=h.json.createObjectNode().put("type","match").put("product_id","BTC-USD").put("sequence",102)
                .put("maker_order_id","00000000-0000-0000-0000-000000000002").put("price","100.10").put("size","0.40");
        h.frame(e);assertEquals(60000000,h.view("BTC-USD").levels().asks().getFirst().quantity());assertTrue(h.view("BTC-USD").ready());
    }}
    @Test void subscriptionErrorFailsClosedAndDoesNotEchoCredentials()throws Exception{try(var h=new Harness()){
        h.sync();h.frame(h.json.createObjectNode().put("type","error").put("message","secret-test-marker"));
        assertTrue(h.call(h.adapter::failed));assertFalse(h.view("BTC-USD").ready());assertFalse(h.call(h.adapter::diagnostics).contains("secret-test-marker"));
    }}
    @Test void unknownFullMessageAndMalformedJsonCloseReadiness()throws Exception{try(var h=new Harness()){
        h.sync();h.frame(h.json.createObjectNode().put("type","unexpected").put("product_id","BTC-USD").put("sequence",102));assertFalse(h.view("BTC-USD").ready());assertTrue(h.view("ETH-USD").ready());
        h.call(()->{h.adapter.acceptFrame("{broken".getBytes(java.nio.charset.StandardCharsets.UTF_8));return null;});assertFalse(h.view("ETH-USD").ready());
    }}
    @Test void snapshotBuildYieldsAndNeverPublishesPartialBook()throws Exception{try(var h=new Harness()){
        var snap=h.json.createObjectNode().put("sequence",100);var bids=snap.putArray("bids");snap.putArray("asks").addArray().add("101.00").add("1").add("00000000-0000-0000-0000-000000010000");
        for(int i=1;i<=130;i++)bids.addArray().add("100.00").add("0.01").add(String.format("00000000-0000-0000-0000-%012d",i));
        h.frame("BTC-USD","initial");byte[] data=h.json.writeValueAsBytes(snap);
        assertFalse(h.call(()->{h.requests.get("BTC-USD").getFirst().accept(data);return h.adapter.views().get("BTC-USD").ready();}));h.turns();assertTrue(h.view("BTC-USD").ready());assertEquals(130000000,h.view("BTC-USD").levels().bids().getFirst().quantity());
    }}
}
