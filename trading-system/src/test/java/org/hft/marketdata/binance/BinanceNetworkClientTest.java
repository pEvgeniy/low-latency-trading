package org.hft.marketdata.binance;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.*;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.*;
import io.netty.handler.codec.http.websocketx.*;
import io.netty.handler.ssl.*;
import org.hft.engine.NettyConfiguration;
import org.junit.jupiter.api.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import java.nio.file.*;
import java.security.KeyStore;
import javax.net.ssl.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
@SuppressWarnings("deprecation")
class BinanceNetworkClientTest {
    static final class Local implements AutoCloseable {
        final EventLoopGroup group=new NioEventLoopGroup(1);
        final EventLoop owner=group.next();
        final Channel server;
        final URI ws,http;
        Local(BiConsumer<ChannelHandlerContext,FullHttpRequest> httpRequest,Consumer<ChannelHandlerContext> handshake)throws Exception{
            this(httpRequest,handshake,null);
        }
        Local(BiConsumer<ChannelHandlerContext,FullHttpRequest> httpRequest,Consumer<ChannelHandlerContext> handshake,SslContext tls)throws Exception{
            server=new ServerBootstrap().group(group).channel(NioServerSocketChannel.class).childHandler(new ChannelInitializer<Channel>(){
                protected void initChannel(Channel channel){if(tls!=null)channel.pipeline().addLast(tls.newHandler(channel.alloc()));channel.pipeline().addLast(new HttpServerCodec(),new HttpObjectAggregator(4096),
                        new SimpleChannelInboundHandler<FullHttpRequest>(){
                            protected void channelRead0(ChannelHandlerContext ctx,FullHttpRequest request){
                                if(request.uri().startsWith("/api/"))httpRequest.accept(ctx,request);else ctx.fireChannelRead(request.retain());
                            }
                        },new WebSocketServerProtocolHandler(WebSocketServerProtocolConfig.newBuilder().websocketPath("/stream").checkStartsWith(true).build()),
                        new ChannelInboundHandlerAdapter(){public void userEventTriggered(ChannelHandlerContext ctx,Object event){
                            if(event instanceof WebSocketServerProtocolHandler.HandshakeComplete)handshake.accept(ctx);
                        }});}
            }).bind("127.0.0.1",0).sync().channel();
            int port=((InetSocketAddress)server.localAddress()).getPort();ws=URI.create((tls==null?"ws":"wss")+"://127.0.0.1:"+port);http=URI.create((tls==null?"http":"https")+"://127.0.0.1:"+port);
        }
        static void response(ChannelHandlerContext ctx,int status,String body){
            var bytes=Unpooled.copiedBuffer(body,StandardCharsets.UTF_8);var response=new DefaultFullHttpResponse(HttpVersion.HTTP_1_1,HttpResponseStatus.valueOf(status),bytes);
            response.headers().setInt(HttpHeaderNames.CONTENT_LENGTH,bytes.readableBytes());ctx.writeAndFlush(response).addListener(ChannelFutureListener.CLOSE);
        }
        public void close()throws Exception{server.close().sync();group.shutdownGracefully(0,1,TimeUnit.SECONDS).sync();}
    }
    @Test void trustedTlsTransfersLargeResponsesAndContinuesWebSocket(@org.junit.jupiter.api.io.TempDir Path temporary)throws Exception{
        Path store=temporary.resolve("local.p12");
        String executable=Path.of(System.getProperty("java.home"),"bin",System.getProperty("os.name").startsWith("Windows")?"keytool.exe":"keytool").toString();
        var keytool=new ProcessBuilder(executable,"-genkeypair","-alias","loopback","-keyalg","RSA","-keysize","2048","-storetype","PKCS12",
                "-keystore",store.toString(),"-storepass","test-only","-dname","CN=localhost","-ext","SAN=IP:127.0.0.1,DNS:localhost","-validity","2","-noprompt")
                .redirectErrorStream(true).redirectOutput(temporary.resolve("keytool.log").toFile()).start();
        if(!keytool.waitFor(10,TimeUnit.SECONDS)){keytool.destroyForcibly();fail("keytool deadline");}assertEquals(0,keytool.exitValue());
        var keys=KeyStore.getInstance("PKCS12");try(var input=Files.newInputStream(store)){keys.load(input,"test-only".toCharArray());}
        var km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());km.init(keys,"test-only".toCharArray());
        var tm=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());tm.init(keys);
        var serverTls=SslContextBuilder.forServer(km).sslProvider(SslProvider.JDK).build();
        var clientTls=SslContextBuilder.forClient().sslProvider(SslProvider.JDK).trustManager(tm).endpointIdentificationAlgorithm("HTTPS").build();
        var frames=new AtomicInteger();var done=new CompletableFuture<Void>();var snapshots=new AtomicInteger();var ref=new AtomicReference<BinanceNetworkClient>();
        try(var local=new Local((ctx,r)->Local.response(ctx,200,"{\"padding\":\""+"x".repeat(64000)+"\"}"),ctx->{
            for(int i=0;i<30;i++)ctx.executor().schedule(()->ctx.writeAndFlush(new TextWebSocketFrame("x".repeat(2048))),i*100L,TimeUnit.MILLISECONDS);
        },serverTls)){
            var c=NettyConfiguration.load(new String[0]);
            var client=new BinanceNetworkClient(local.owner,c,local.ws,local.http,()->ref.get().metadata(meta->{
                assertTrue(meta.length>64000);for(String symbol:c.symbols())ref.get().snapshot(symbol,1,bytes->{
                    assertTrue(bytes.length>64000);if(snapshots.incrementAndGet()==3)done.complete(null);
                },done::completeExceptionally);
            },done::completeExceptionally),()->{},bytes->frames.incrementAndGet(),message->done.completeExceptionally(new AssertionError(message)),clientTls);ref.set(client);
            try{local.owner.execute(client::connect);done.get(10,TimeUnit.SECONDS);assertTrue(frames.get()>10);}
            finally{local.owner.submit(client::close).get(2,TimeUnit.SECONDS);}
        }
    }
    @Test void websocketContinuesWhileThreeSnapshotsUseSameEventLoop()throws Exception{
        var frames=new AtomicInteger();var snapshots=new AtomicInteger();var done=new CompletableFuture<Void>();var errors=new AtomicReference<Throwable>();var ref=new AtomicReference<BinanceNetworkClient>();
        try(var local=new Local((ctx,request)->Local.response(ctx,200,"{\"lastUpdateId\":100,\"bids\":[],\"asks\":[]}"),ctx->{
            for(int i=0;i<30;i++)ctx.executor().schedule(()->ctx.writeAndFlush(new TextWebSocketFrame("{}")),i*100L,TimeUnit.MILLISECONDS);
        })){
            var config=NettyConfiguration.load(new String[0]);
            var client=new BinanceNetworkClient(local.owner,config,local.ws,local.http,()->ref.get().metadata(bytes->{
                assertTrue(local.owner.inEventLoop());
                for(String symbol:config.symbols())ref.get().snapshot(symbol,1,result->{if(snapshots.incrementAndGet()==3)done.complete(null);},done::completeExceptionally);
            },done::completeExceptionally),()->{},bytes->frames.incrementAndGet(),message->{errors.set(new AssertionError(message));done.completeExceptionally(errors.get());});ref.set(client);
            try{local.owner.execute(client::connect);done.get(8,TimeUnit.SECONDS);assertEquals(3,snapshots.get());assertTrue(frames.get()>10);assertNull(errors.get());}
            finally{local.owner.submit(client::close).get(2,TimeUnit.SECONDS);}
        }
    }
    @Test void realDisconnectReconnectIsDeduplicatedAndBackedOff()throws Exception{
        var handshakes=new AtomicInteger();var connections=new AtomicInteger();var done=new CompletableFuture<Void>();
        try(var local=new Local((ctx,r)->Local.response(ctx,200,"{}"),ctx->{if(handshakes.incrementAndGet()==1)ctx.executor().schedule((Runnable)ctx::close,100,TimeUnit.MILLISECONDS);})){
            var client=new BinanceNetworkClient(local.owner,NettyConfiguration.load(new String[0]),local.ws,local.http,
                    ()->{if(connections.incrementAndGet()==2)done.complete(null);},()->{},bytes->{},message->{});
            long start=System.nanoTime();try{local.owner.execute(client::connect);done.get(6,TimeUnit.SECONDS);
                assertEquals(2,connections.get());assertTrue(System.nanoTime()-start>=TimeUnit.SECONDS.toNanos(1));assertEquals(1,local.owner.submit(client::reconnects).get());}
            finally{local.owner.submit(client::close).get(2,TimeUnit.SECONDS);}
        }
    }
    @Test void httpPayloadBoundFailsAndReleasesConnection()throws Exception{
        try(var local=new Local((ctx,r)->Local.response(ctx,200,"x".repeat(1024)),ctx->{})){
            var d=NettyConfiguration.load(new String[0]);var config=new NettyConfiguration(d.mode(),d.symbols(),1000,1024,128,100,4096,100,2,1000,10,3000,100,1000,0,0);
            var done=new CompletableFuture<Throwable>();
            var client=new BinanceNetworkClient(local.owner,config,local.ws,local.http,()->{},()->{},bytes->{},message->{});
            try{local.owner.execute(()->client.metadata(bytes->done.completeExceptionally(new AssertionError("oversized HTTP accepted")),done::complete));assertNotNull(done.get(3,TimeUnit.SECONDS));}
            finally{local.owner.submit(client::close).get(2,TimeUnit.SECONDS);}
        }
    }
    @Test void httpTimeoutIsBoundedAndCancelsPendingChannel()throws Exception{
        try(var local=new Local((ctx,r)->{},ctx->{})){
            var d=NettyConfiguration.load(new String[0]);var c=new NettyConfiguration(d.mode(),d.symbols(),1000,1024,1024,100,4096,100,2,200,10,3000,100,1000,0,0);
            var done=new CompletableFuture<Throwable>();var client=new BinanceNetworkClient(local.owner,c,local.ws,local.http,()->{},()->{},bytes->{},message->{});
            try{local.owner.execute(()->client.metadata(bytes->done.completeExceptionally(new AssertionError("unexpected response")),done::complete));
                assertInstanceOf(TimeoutException.class,done.get(2,TimeUnit.SECONDS));assertTrue(local.owner.submit(client::diagnostics).get().contains("pending=0"));
            }finally{local.owner.submit(client::close).get(2,TimeUnit.SECONDS);}
        }
    }
    @Test void http429HonorsRetryAfterAcrossSubsequentRequests()throws Exception{
        var calls=new AtomicInteger();var done=new CompletableFuture<Void>();var ref=new AtomicReference<BinanceNetworkClient>();
        try(var local=new Local((ctx,r)->{
            if(calls.incrementAndGet()==1){var response=new DefaultFullHttpResponse(HttpVersion.HTTP_1_1,HttpResponseStatus.TOO_MANY_REQUESTS,Unpooled.EMPTY_BUFFER);
                response.headers().setInt(HttpHeaderNames.CONTENT_LENGTH,0).set(HttpHeaderNames.RETRY_AFTER,"2");ctx.writeAndFlush(response).addListener(ChannelFutureListener.CLOSE);
            }else Local.response(ctx,200,"{}");
        },ctx->{})){
            var client=new BinanceNetworkClient(local.owner,NettyConfiguration.load(new String[0]),local.ws,local.http,()->{},()->{},bytes->{},message->{});ref.set(client);
            long start=System.nanoTime();
            try{local.owner.execute(()->client.metadata(bytes->done.completeExceptionally(new AssertionError("429 expected")),error->
                    ref.get().metadata(bytes->done.complete(null),done::completeExceptionally)));
                done.get(5,TimeUnit.SECONDS);assertEquals(2,calls.get());assertTrue(System.nanoTime()-start>=TimeUnit.SECONDS.toNanos(2));
            }finally{local.owner.submit(client::close).get(2,TimeUnit.SECONDS);}
        }
    }
}
