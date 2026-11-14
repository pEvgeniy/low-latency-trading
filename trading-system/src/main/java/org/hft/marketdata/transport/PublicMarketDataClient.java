package org.hft.marketdata.transport;


import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.*;
import io.netty.channel.socket.nio.*;
import io.netty.handler.codec.http.*;
import io.netty.handler.codec.http.websocketx.*;
import io.netty.handler.ssl.*;
import io.netty.resolver.dns.*;
import io.netty.util.concurrent.ScheduledFuture;
import org.hft.engine.NettyConfiguration;
import java.net.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.*;

/** Public market-data-only WSS/HTTPS transport. Every channel uses the same supplied owner.
 * No authenticated routes, API keys or order-entry methods exist. */
public class PublicMarketDataClient {
    public interface Protocol {
        URI websocket(); URI rest(); String websocketPath(List<String> symbols);
        String metadataPath(List<String> symbols); String snapshotPath(String symbol,int limit);
        default String subscription(List<String> symbols) { return null; }
        default long httpSpacingMillis(int snapshotLimit){return 1000;}
        default String heartbeat(){return null;}
        default long heartbeatMillis(){return 20000;}
    }
    private final Protocol protocol;
    public PublicMarketDataClient(EventLoop owner,NettyConfiguration config,Protocol protocol,Runnable connected,Runnable disconnected,
            Consumer<byte[]> frames,Consumer<String> failure)throws Exception {
        this(owner,config,protocol.websocket(),protocol.rest(),connected,disconnected,frames,failure,null,protocol,true);
    }
    private final EventLoop owner;
    private final NettyConfiguration config;
    private final URI wsBase,restBase;
    private final SslContext ssl;
    private final DnsAddressResolverGroup resolver=new DnsAddressResolverGroup(NioDatagramChannel.class,DefaultDnsServerAddressStreamProvider.INSTANCE);
    private final Runnable connected,disconnected;
    private final Consumer<byte[]> frames;
    private final Consumer<String> failure;
    private final Map<String,Pending> requests=new HashMap<>();
    private Channel websocket;
    private ScheduledFuture<?> reconnect,rotation,heartbeat;
    private boolean stopping,connecting;
    private int attempt;
    private long reconnects,nextHttp,blockedUntil,nextConnect,httpStarted,httpCompleted,httpFailed,wsBytes;
    private final class Pending {
        final String key; final Consumer<byte[]> success; final Consumer<Throwable> error;
        Channel channel; ScheduledFuture<?> start,timeout; boolean done,sent;long plaintext;
        Pending(String key,Consumer<byte[]> success,Consumer<Throwable> error){this.key=key;this.success=success;this.error=error;}
        void cancel(){done=true;if(start!=null)start.cancel(false);if(timeout!=null)timeout.cancel(false);if(channel!=null)channel.close();requests.remove(key,this);}
        void finish(byte[] bytes,Throwable cause){if(done)return;if(cause==null)httpCompleted++;else httpFailed++;cancel();if(!stopping){if(cause==null)success.accept(bytes);else error.accept(cause);}}
    }
    /** Protected loopback-only seam for transport integration tests. */
    protected PublicMarketDataClient(EventLoop owner,NettyConfiguration config,URI wsBase,URI restBase,Runnable connected,Runnable disconnected,
            Consumer<byte[]> frames,Consumer<String> failure,SslContext trust,Protocol protocol)throws Exception {
        this(owner,config,wsBase,restBase,connected,disconnected,frames,failure,trust,protocol,false);
    }
    private PublicMarketDataClient(EventLoop owner,NettyConfiguration config,URI wsBase,URI restBase,Runnable connected,Runnable disconnected,
            Consumer<byte[]> frames,Consumer<String> failure,SslContext trust,Protocol protocol,boolean production)throws Exception {
        this.owner=owner;this.config=config;this.connected=connected;this.disconnected=disconnected;this.frames=frames;this.failure=failure;
        this.wsBase=wsBase;this.restBase=restBase;this.protocol=Objects.requireNonNull(protocol);
        if(!production&&(!InetAddress.getByName(wsBase.getHost()).isLoopbackAddress()||!InetAddress.getByName(restBase.getHost()).isLoopbackAddress()))throw new IllegalArgumentException("test endpoint must be loopback");
        if(production&&(!wsBase.getScheme().equals("wss")||!restBase.getScheme().equals("https")))throw new IllegalArgumentException("production TLS required");
        ssl=trust==null?SslContextBuilder.forClient().sslProvider(SslProvider.JDK).endpointIdentificationAlgorithm("HTTPS").build():trust;
        nextHttp=blockedUntil=nextConnect=System.nanoTime();
    }
    private void check(){if(!owner.inEventLoop())throw new IllegalStateException("network mutation outside owner");}
    public void connect(){
        check();if(stopping||connecting||(websocket!=null&&websocket.isActive()))return;
        if(attempt>=config.maxAttempts()){failure.accept("WebSocket retry exhaustion");return;}
        long now=System.nanoTime();
        if(now<nextConnect){scheduleConnect(TimeUnit.NANOSECONDS.toMillis(nextConnect-now)+1);return;}
        nextConnect=now+TimeUnit.SECONDS.toNanos(1);connecting=true;attempt++;
        URI uri=URI.create(wsBase+protocol.websocketPath(config.symbols()));
        var future=bootstrap().handler(new ChannelInitializer<Channel>(){
            @Override protected void initChannel(Channel ch){
                if(uri.getScheme().equals("wss"))ch.pipeline().addLast(ssl.newHandler(ch.alloc(),uri.getHost(),port(uri)));
                ch.pipeline().addLast(new io.netty.handler.timeout.ReadTimeoutHandler(45)); // Server ping is expected every 20 seconds.
                ch.pipeline().addLast(new ChannelInboundHandlerAdapter(){public void channelRead(ChannelHandlerContext ctx,Object message){
                    if(message instanceof io.netty.buffer.ByteBuf bytes)wsBytes+=bytes.readableBytes();ctx.fireChannelRead(message);
                }});
                ch.pipeline().addLast(new HttpClientCodec(),new HttpObjectAggregator(config.maxHttpBytes()),
                        new WebSocketClientProtocolHandler(WebSocketClientProtocolConfig.newBuilder().webSocketUri(uri)
                                .version(WebSocketVersion.V13).maxFramePayloadLength(config.maxFrameBytes()).handleCloseFrames(true)
                                .dropPongFrames(false).handshakeTimeoutMillis(config.requestTimeoutMillis()).build()),
                        new WebSocketFrameAggregator(config.maxFrameBytes()),
                        new PublicWebSocketHandler(config.maxFrameBytes(),()->{
                            if(stopping)return;
                            connecting=false;attempt=0;
                            rotation=owner.schedule(()->{if(websocket!=null)websocket.close();},23*60+50,TimeUnit.MINUTES);
                            String subscribe=protocol.subscription(config.symbols());
                            if(subscribe!=null)websocket.writeAndFlush(new TextWebSocketFrame(subscribe));
                            String ping=protocol.heartbeat();
                            if(ping!=null)heartbeat=owner.scheduleAtFixedRate(()->{
                                if(!stopping&&websocket!=null&&websocket.isActive())websocket.writeAndFlush(new TextWebSocketFrame(ping));
                            },protocol.heartbeatMillis(),protocol.heartbeatMillis(),TimeUnit.MILLISECONDS);
                            connected.run();
                        },PublicMarketDataClient.this::lost,frames,e->failure.accept("WebSocket: "+e)));
            }
        }).connect(uri.getHost(),port(uri));
        websocket=future.channel();
        future.addListener((ChannelFutureListener)done->{if(!done.isSuccess()){failure.accept("WSS connect: "+done.cause());lost();}});
    }
    private Bootstrap bootstrap(){return new Bootstrap().group(owner).channel(NioSocketChannel.class).resolver(resolver)
            .option(ChannelOption.CONNECT_TIMEOUT_MILLIS,(int)config.requestTimeoutMillis());}
    private static int port(URI uri){return uri.getPort()>=0?uri.getPort():uri.getScheme().equals("https")||uri.getScheme().equals("wss")?443:80;}
    private void lost(){
        check();connecting=false;if(rotation!=null)rotation.cancel(false);if(heartbeat!=null)heartbeat.cancel(false);
        if(stopping)return;
        disconnected.run();
        for(var pending:List.copyOf(requests.values()))pending.cancel();
        if(reconnect==null||reconnect.isDone()){
            reconnects++;
            long base=Math.min(30000,Math.max(1000,config.retryMillis())*(1L<<Math.min(attempt,4)));
            scheduleConnect(base+ThreadLocalRandom.current().nextLong(Math.max(1,base/4)));
        }
    }
    private void scheduleConnect(long delay){
        if(stopping||reconnect!=null&&!reconnect.isDone())return;
        reconnect=owner.schedule(()->{reconnect=null;connect();},delay,TimeUnit.MILLISECONDS);
    }
    public long reconnects(){check();return reconnects;}
    public String diagnostics(){check();return "WS(active="+(websocket!=null&&websocket.isActive())+", autoRead="+(websocket!=null&&websocket.config().isAutoRead())+", bytes="+wsBytes
            +") HTTP(started="+httpStarted+", completed="+httpCompleted+", failed="+httpFailed+", pending="+requests.size()+") "+requests.values().stream().map(p->{
                if(p.channel==null)return p.key+":paced";var tls=p.channel.pipeline().get(SslHandler.class);
                return p.key+":tcp="+p.channel.isActive()+",tls="+(tls==null?"plain":tls.handshakeFuture().isSuccess())+",sent="+p.sent+",bytes="+p.plaintext;
            }).sorted().toList();}
    public void metadata(Consumer<byte[]> success,Consumer<Throwable> error){
        http("metadata",protocol.metadataPath(config.symbols()),success,error);
    }
    public void snapshot(String symbol,long generation,Consumer<byte[]> success,Consumer<Throwable> error){
        if(!config.symbols().contains(symbol))throw new IllegalArgumentException("unconfigured symbol");
        http(symbol,protocol.snapshotPath(symbol,config.snapshotLimit()),success,error);
    }
    public void productMetadata(String symbol,Consumer<byte[]> success,Consumer<Throwable> error){
        if(!config.symbols().contains(symbol))throw new IllegalArgumentException("product metadata");
        http("product:"+symbol,protocol.metadataPath(List.of(symbol)),success,error);
    }
    private void http(String key,String path,Consumer<byte[]> success,Consumer<Throwable> error){
        check();if(stopping)return;
        var previous=requests.get(key);if(previous!=null)previous.cancel();
        if(requests.size()>=config.symbols().size()+1){error.accept(new IllegalStateException("pending HTTP bound"));return;}
        var pending=new Pending(key,success,error);requests.put(key,pending);
        long now=System.nanoTime(),start=Math.max(now,Math.max(nextHttp,blockedUntil));
        nextHttp=deadline(start,TimeUnit.MILLISECONDS.toNanos(protocol.httpSpacingMillis(config.snapshotLimit())));
        pending.timeout=owner.schedule(()->pending.finish(null,new java.util.concurrent.TimeoutException("HTTPS deadline: "+key)),
                config.requestTimeoutMillis(),TimeUnit.MILLISECONDS);
        long delay;try{delay=Math.max(0,Math.subtractExact(start,now));}catch(ArithmeticException distant){delay=Long.MAX_VALUE;}
        pending.start=owner.schedule(()->startHttp(pending,path),delay,TimeUnit.NANOSECONDS);
    }
    private static long deadline(long now,long delay){try{return Math.addExact(now,delay);}catch(ArithmeticException distant){return Long.MAX_VALUE;}}
    private void startHttp(Pending pending,String path){
        if(pending.done||stopping)return;
        httpStarted++;
        var future=bootstrap().handler(new ChannelInitializer<Channel>(){
            @Override protected void initChannel(Channel ch){
                if(restBase.getScheme().equals("https"))ch.pipeline().addLast(ssl.newHandler(ch.alloc(),restBase.getHost(),port(restBase)));
                ch.pipeline().addLast(new ChannelInboundHandlerAdapter(){public void channelRead(ChannelHandlerContext ctx,Object message){
                    if(message instanceof io.netty.buffer.ByteBuf bytes)pending.plaintext+=bytes.readableBytes();ctx.fireChannelRead(message);
                }});
                ch.pipeline().addLast(new HttpClientCodec(),new HttpObjectAggregator(config.maxHttpBytes()),
                        new SimpleChannelInboundHandler<FullHttpResponse>(){
                            @Override protected void channelRead0(ChannelHandlerContext ctx,FullHttpResponse response){
                                if(response.status().code()!=200){
                                    if(response.status().code()==429||response.status().code()==418){
                                        long seconds=60;try{seconds=Long.parseLong(response.headers().get(HttpHeaderNames.RETRY_AFTER,"60"));}catch(NumberFormatException ignored){}
                                        long wait=TimeUnit.SECONDS.toNanos(Math.max(seconds,1));
                                        try{blockedUntil=Math.addExact(System.nanoTime(),wait);}catch(ArithmeticException huge){blockedUntil=Long.MAX_VALUE;}
                                    }
                                    pending.finish(null,new IllegalStateException("HTTPS "+response.status()+" retry-after="+response.headers().get(HttpHeaderNames.RETRY_AFTER)));return;
                                }
                                byte[] bytes=new byte[response.content().readableBytes()];response.content().readBytes(bytes);pending.finish(bytes,null);
                            }
                            @Override public void exceptionCaught(ChannelHandlerContext ctx,Throwable cause){pending.finish(null,cause);ctx.close();}
                            @Override public void channelInactive(ChannelHandlerContext ctx){if(!pending.done)pending.finish(null,new IllegalStateException("HTTPS closed before response"));}
                        });
            }
        }).connect(restBase.getHost(),port(restBase));
        pending.channel=future.channel();
        future.addListener((ChannelFutureListener)done->{
            if(!done.isSuccess()){pending.finish(null,done.cause());return;}
            if(pending.done){done.channel().close();return;}
            var request=new DefaultFullHttpRequest(HttpVersion.HTTP_1_1,HttpMethod.GET,path,Unpooled.EMPTY_BUFFER);
            request.headers().set(HttpHeaderNames.HOST,restBase.getHost()).set(HttpHeaderNames.CONNECTION,HttpHeaderValues.CLOSE)
                    .set(HttpHeaderNames.USER_AGENT,"LLT025-read-only-lab").set(HttpHeaderNames.ACCEPT,"application/json")
                    .set(HttpHeaderNames.ACCEPT_ENCODING,HttpHeaderValues.IDENTITY);
            done.channel().writeAndFlush(request).addListener((ChannelFutureListener)sent->{pending.sent=sent.isSuccess();if(!sent.isSuccess())pending.finish(null,sent.cause());});
        });
    }
    public void close(){check();if(stopping)return;stopping=true;
        if(reconnect!=null)reconnect.cancel(false);if(rotation!=null)rotation.cancel(false);if(heartbeat!=null)heartbeat.cancel(false);
        for(var pending:List.copyOf(requests.values()))pending.cancel();
        if(websocket!=null)websocket.close();resolver.close();
    }
}
