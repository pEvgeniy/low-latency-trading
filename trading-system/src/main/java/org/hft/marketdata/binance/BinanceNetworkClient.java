package org.hft.marketdata.binance;

import io.netty.channel.EventLoop;
import io.netty.handler.ssl.SslContext;
import org.hft.engine.NettyConfiguration;
import org.hft.marketdata.transport.PublicMarketDataClient;
import java.net.URI;
import java.util.function.Consumer;

/** Compatibility facade for the existing Binance runtime and transport regression tests. */
public final class BinanceNetworkClient extends PublicMarketDataClient {
    public static final URI WS=URI.create("wss://data-stream.binance.vision:443");
    public static final URI REST=URI.create("https://data-api.binance.vision");
    public BinanceNetworkClient(EventLoop o,NettyConfiguration c,Runnable up,Runnable down,Consumer<byte[]> f,Consumer<String> e)throws Exception {super(o,c,BinanceProtocol.INSTANCE,up,down,f,e);}
    BinanceNetworkClient(EventLoop o,NettyConfiguration c,URI w,URI r,Runnable up,Runnable down,Consumer<byte[]> f,Consumer<String> e)throws Exception {super(o,c,w,r,up,down,f,e,null,BinanceProtocol.INSTANCE);}
    BinanceNetworkClient(EventLoop o,NettyConfiguration c,URI w,URI r,Runnable up,Runnable down,Consumer<byte[]> f,Consumer<String> e,SslContext ssl)throws Exception {super(o,c,w,r,up,down,f,e,ssl,BinanceProtocol.INSTANCE);}
}
