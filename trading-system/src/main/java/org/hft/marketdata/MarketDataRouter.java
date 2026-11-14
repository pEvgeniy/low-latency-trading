package org.hft.marketdata;

import io.netty.channel.EventLoop;
import org.hft.engine.NettyConfiguration;
import org.hft.marketdata.binance.BinanceDepthDecoder;
import java.util.*;
import java.util.function.*;

/** Symbol routing and ownership boundary; no thread, queue or JVM per instrument. */
public final class MarketDataRouter {
    @FunctionalInterface public interface SnapshotSource {
        void request(String symbol,long generation,Consumer<byte[]> success,Consumer<Throwable> failure);
    }
    private final EventLoop owner;
    private final Map<String,InstrumentMetadata> metadata;
    private final Map<String,InstrumentContext> contexts=new LinkedHashMap<>();
    private final BinanceDepthDecoder decoder;
    private final LongSupplier clock;
    private long unknown;
    public MarketDataRouter(EventLoop owner,Map<String,InstrumentMetadata> metadata,NettyConfiguration config,SnapshotSource source,LongSupplier clock){
        this.owner=owner;this.metadata=Map.copyOf(metadata);this.clock=clock;decoder=new BinanceDepthDecoder(config.maxFrameBytes());
        for(String symbol:config.symbols())contexts.put(symbol,new InstrumentContext(owner,Objects.requireNonNull(metadata.get(symbol)),config,decoder,source,clock));
    }
    public void assertOwner(){if(!owner.inEventLoop())throw new IllegalStateException("Trading state mutation outside owner EventLoop");}
    public void frame(byte[] bytes){
        assertOwner();
        try{var update=decoder.update(bytes,metadata,clock.getAsLong());contexts.get(update.symbol()).update(update);}
        catch(BinanceDepthDecoder.Invalid bad){
            if(contexts.containsKey(bad.symbol()))contexts.get(bad.symbol()).invalid(bad.getMessage());
            else if(!bad.symbol().isEmpty())unknown++;
            else{contexts.values().forEach(c->c.invalid(bad.getMessage()));throw bad;}
        }
    }
    public void connected(){assertOwner();contexts.values().forEach(InstrumentContext::connected);}
    public void disconnected(){assertOwner();contexts.values().forEach(InstrumentContext::disconnected);}
    public void time(){assertOwner();contexts.values().forEach(InstrumentContext::time);}
    public void stop(){assertOwner();contexts.values().forEach(InstrumentContext::stop);}
    public InstrumentContext context(String symbol){assertOwner();return Objects.requireNonNull(contexts.get(symbol));}
    public List<InstrumentContext.Status> status(){assertOwner();return contexts.values().stream().map(InstrumentContext::status).toList();}
    public long unknownSymbols(){assertOwner();return unknown;}
}
