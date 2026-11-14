package org.hft.marketdata.binance;

import com.fasterxml.jackson.databind.*;
import io.netty.channel.EventLoop;
import org.hft.engine.NettyConfiguration;
import org.hft.marketdata.*;
import java.io.IOException;
import java.util.*;
import java.util.function.*;

/** Deterministic protocol-shaped fixtures, loaded before starting the EventLoop. No network fallback. */
public final class FixtureReplay implements MarketDataRouter.SnapshotSource {
    private record Reply(long generation,Consumer<byte[]> success) { }
    private final byte[] metadata;
    private final Map<String,Map<String,byte[]>> data=new LinkedHashMap<>();
    private final Map<String,Reply> replies=new LinkedHashMap<>();
    private final List<String> symbols;
    public FixtureReplay(NettyConfiguration config)throws IOException{
        symbols=config.symbols();var mapper=new ObjectMapper();
        try(var in=FixtureReplay.class.getResourceAsStream("/fixtures/binance-depth.json")){
            if(in==null)throw new IOException("missing Binance fixtures");var root=mapper.readTree(in);metadata=mapper.writeValueAsBytes(root.path("exchangeInfo"));
            for(String symbol:symbols){
                var fixture=root.path(symbol);if(!fixture.isObject())throw new IOException("no offline fixture for "+symbol);
                var stages=new LinkedHashMap<String,byte[]>();
                for(var entry:fixture.properties())stages.put(entry.getKey(),mapper.writeValueAsBytes(entry.getValue()));
                data.put(symbol,Map.copyOf(stages));
            }
        }
    }
    public byte[] metadata(){return metadata.clone();}
    public byte[] bytes(String symbol,String stage){return Objects.requireNonNull(data.get(symbol).get(stage)).clone();}
    @Override public void request(String symbol,long generation,Consumer<byte[]> success,Consumer<Throwable> error){replies.put(symbol,new Reply(generation,success));}
    private void deliver(String symbol,String stage){var reply=Objects.requireNonNull(replies.remove(symbol),"fixture snapshot request");reply.success().accept(bytes(symbol,stage));}
    public void run(EventLoop owner,MarketDataRouter router,Consumer<byte[]> frames,Consumer<String> checkpoint,Runnable completed,Consumer<Throwable> failed){
        try{
            router.connected();
            for(String symbol:symbols)frames.accept(bytes(symbol,"initial"));
            checkpoint.accept("BUFFERING / snapshot requested");
            for(String symbol:symbols)deliver(symbol,"snapshot");
            owner.execute(()->{
                try{
                    for(String symbol:symbols){check(router.context(symbol).state()==InstrumentContext.State.SYNCED,"initial SYNCED");check(router.context(symbol).status().lastUpdateId()==101,"initial sequence");}
                    checkpoint.accept("all instruments SYNCED / SHADOW");
                    for(String symbol:symbols){
                        var peers=new LinkedHashMap<String,org.hft.orderbook.L2OrderBook.View>();
                        for(String peer:symbols)if(!peer.equals(symbol))peers.put(peer,router.context(peer).book());
                        frames.accept(bytes(symbol,"update"));
                        for(var peer:peers.entrySet())check(peer.getValue().equals(router.context(peer.getKey()).book()),"independent symbol state");
                    }
                    String recovering=symbols.getFirst();frames.accept(bytes(recovering,"gap"));
                    check(router.context(recovering).state()!=InstrumentContext.State.SYNCED,"gap closes shadow gate");
                    check(router.context(recovering).status().shadowBid().isEmpty(),"no shadow quote on gap");
                    for(String peer:symbols)if(!peer.equals(recovering)){
                        frames.accept(bytes(peer,"peer"));check(router.context(peer).state()==InstrumentContext.State.SYNCED,"peer remains SYNCED");
                    }
                    checkpoint.accept("local gap / peers remain SYNCED");
                    deliver(recovering,"recovery");frames.accept(bytes(recovering,"bridge"));
                    owner.execute(()->{
                        try{
                            for(String symbol:symbols){
                                var context=router.context(symbol);check(context.state()==InstrumentContext.State.SYNCED,"final SYNCED");
                                check(context.status().lastUpdateId()==(symbol.equals(recovering)?106:103),"final sequence");
                                check(!context.status().shadowBid().isEmpty()&&!context.status().shadowAsk().isEmpty(),"SHADOW decision");
                                var expected=new BinanceDepthDecoder(configuredLimit()).snapshot(bytes(symbol,symbol.equals(recovering)?"expectedRecovered":"expectedPeer"),
                                        new BinanceDepthDecoder(configuredLimit()).metadata(metadata,symbols).get(symbol));
                                var book=new org.hft.orderbook.L2OrderBook(20000);book.snapshot(expected.bids(),expected.asks());
                                check(book.view().equals(context.book()),"exact final L2 levels");
                            }
                            checkpoint.accept("recovery complete / all SYNCED");completed.run();
                        }catch(Throwable e){failed.accept(e);}
                    });
                }catch(Throwable e){failed.accept(e);}
            });
        }catch(Throwable e){failed.accept(e);}
    }
    private static int configuredLimit(){return 1048576;}
    private static void check(boolean condition,String label){if(!condition)throw new IllegalStateException("fixture assertion: "+label);}
}
