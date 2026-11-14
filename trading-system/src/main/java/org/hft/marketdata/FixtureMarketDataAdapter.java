package org.hft.marketdata;

import com.fasterxml.jackson.databind.*;
import io.netty.channel.EventLoop;
import org.hft.engine.ApplicationConfiguration;
import org.hft.marketdata.binance.*;
import org.hft.marketdata.bybit.*;
import org.hft.marketdata.coinbase.CoinbaseMarketDataAdapter;
import java.util.*;
import java.util.function.*;

/** Offline sources still pass through the venue's real decoder and synchronization state machine. */
public final class FixtureMarketDataAdapter implements MarketDataAdapter {
    private final EventLoop owner;
    private final ApplicationConfiguration config;
    private final LongSupplier clock;
    private final CoinbaseMarketDataAdapter coinbase;
    private final BybitMarketDataAdapter bybit;
    private final Map<String,Consumer<BybitMarketDataAdapter.Bootstrap>> bybitSnapshots=new HashMap<>();
    private final FixtureReplay binance;
    private final MarketDataRouter router;
    private final Map<String,InstrumentMetadata> metadata;
    private final Map<String,Consumer<byte[]>> snapshots=new HashMap<>();
    private final Map<String,Long> sequences=new HashMap<>();
    private final JsonNode fixture;
    private final ObjectMapper json=new ObjectMapper();
    public FixtureMarketDataAdapter(EventLoop owner,ApplicationConfiguration config,LongSupplier clock)throws Exception{
        this.owner=owner;this.config=config;this.clock=clock;
        if(config.venue()==ApplicationConfiguration.Venue.COINBASE_EXCHANGE){
            try(var in=getClass().getResourceAsStream("/fixtures/coinbase-l3.json")){if(in==null)throw new IllegalStateException("missing Coinbase fixture");fixture=json.readTree(in);}
            metadata=Map.of();binance=null;router=null;bybit=null;
            coinbase=new CoinbaseMarketDataAdapter(owner,config,clock,json.writeValueAsBytes(fixture.get("products")),(s,g,ok,bad)->snapshots.put(s,ok));
            for(String s:config.symbols())if(!fixture.has(s))throw new IllegalArgumentException("no fixture for "+s);
        }else if(config.venue()==ApplicationConfiguration.Venue.BYBIT_SPOT){
            try(var in=getClass().getResourceAsStream("/fixtures/bybit-depth.json")){if(in==null)throw new IllegalStateException("missing Bybit fixture");fixture=json.readTree(in);}
            coinbase=null;binance=null;router=null;var products=new LinkedHashMap<String,byte[]>();var metas=new LinkedHashMap<String,InstrumentMetadata>();
            for(String symbol:config.symbols()){
                if(!fixture.has(symbol))throw new IllegalArgumentException("no Bybit fixture for "+symbol);
                byte[] product=bytes(fixture.get(symbol).get("metadata"));products.put(symbol,product);metas.put(symbol,new BybitDecoder(config.network().maxHttpBytes()).metadata(product,symbol));
            }
            metadata=Map.copyOf(metas);bybit=new BybitMarketDataAdapter(owner,config,clock,products,(s,g,ok,bad)->bybitSnapshots.put(s,ok));
        }else{fixture=null;coinbase=null;bybit=null;binance=new FixtureReplay(config.network());metadata=new BinanceDepthDecoder(config.network().maxHttpBytes()).metadata(binance.metadata(),config.symbols());
            router=new MarketDataRouter(owner,metadata,config.network(),(s,g,ok,bad)->snapshots.put(s,ok),clock);}
    }
    private void check(){if(!owner.inEventLoop())throw new IllegalStateException("fixture owner");}
    public void start(){check();if(coinbase!=null){coinbase.start();for(String s:config.symbols()){
            sequences.put(s,101L);frame(s,"initial");snapshots.remove(s).accept(bytes(fixture.get(s).get("snapshot")));}}
        else if(bybit!=null){bybit.start();for(String s:config.symbols()){bybit.acceptFrame(bytes(fixture.get(s).get("initial")));deliverBybit(s,"snapshot");}}
        else{router.connected();for(String s:config.symbols()){router.frame(binance.bytes(s,"initial"));snapshots.remove(s).accept(binance.bytes(s,"snapshot"));sequences.put(s,101L);}}}
    private byte[] bytes(JsonNode n){try{return json.writeValueAsBytes(n);}catch(Exception e){throw new IllegalStateException(e);}}
    private void deliverBybit(String s,String stage){var ok=Objects.requireNonNull(bybitSnapshots.remove(s),"Bybit snapshot request");ok.accept(new BybitMarketDataAdapter.Bootstrap(metadata.get(s),bytes(fixture.get(s).get(stage))));}
    private void frame(String s,String stage){coinbase.acceptFrame(bytes(fixture.get(s).get(stage)));}
    public void gap(String s){check();if(coinbase!=null){frame(s,"gap");sequences.put(s,105L);}else if(bybit!=null)bybit.acceptFrame(bytes(fixture.get(s).get("gap")));else router.frame(binance.bytes(s,"gap"));}
    public void recover(String s){check();if(bybit!=null){deliverBybit(s,"recovery");bybit.acceptFrame(bytes(fixture.get(s).get("bridge")));return;}var callback=snapshots.remove(s);if(callback==null)throw new IllegalStateException("no requested recovery snapshot");
        callback.accept(coinbase!=null?bytes(fixture.get(s).get("recovery")):binance.bytes(s,"recovery"));
        if(coinbase!=null){frame(s,"bridge");sequences.put(s,106L);}else router.frame(binance.bytes(s,"bridge"));}
    public void adverse(String s){check();if(coinbase!=null){for(JsonNode event:fixture.get(s).get("adverse"))coinbase.acceptFrame(bytes(event));sequences.put(s,104L);}
        else if(bybit!=null){for(JsonNode event:fixture.get(s).get("adverse"))bybit.acceptFrame(bytes(event));}
        else{
            var context=router.context(s);var levels=context.book();var m=metadata.get(s);long next=context.status().lastUpdateId()+1;
            long shift=Math.max(1,levels.bids().getFirst().priceTicks()/100);
            var frame=json.createObjectNode().put("stream",s.toLowerCase(Locale.ROOT)+"@depth@100ms");
            var data=frame.putObject("data").put("e","depthUpdate").put("E",1).put("s",s).put("U",next).put("u",next);
            var bids=data.putArray("b");var asks=data.putArray("a");
            for(var level:levels.bids())bids.addArray().add(m.priceText(level.priceTicks())).add("0");
            for(var level:levels.asks())asks.addArray().add(m.priceText(level.priceTicks())).add("0");
            for(var level:levels.bids())bids.addArray().add(m.priceText(level.priceTicks()-shift)).add(m.quantityText(level.quantity()));
            for(var level:levels.asks())asks.addArray().add(m.priceText(level.priceTicks()-shift)).add(m.quantityText(level.quantity()));
            router.frame(bytes(frame));
        }}
    public void tick(){check();if(coinbase!=null)coinbase.tick();else if(bybit!=null)bybit.tick();else router.time();}
    public Map<String,View> views(){check();if(coinbase!=null)return coinbase.views();if(bybit!=null)return bybit.views();var out=new LinkedHashMap<String,View>();for(var s:router.status())out.put(s.symbol(),new View(metadata.get(s.symbol()),s.lastUpdateId(),router.context(s.symbol()).freshNanos(),s.bookReady(),s.state().name(),router.context(s.symbol()).book(),""));return Map.copyOf(out);}
    public String diagnostics(){check();return "OFFLINE venue protocol fixtures";}
    public void close(){check();if(coinbase!=null)coinbase.close();else if(bybit!=null)bybit.close();else router.stop();}
}
