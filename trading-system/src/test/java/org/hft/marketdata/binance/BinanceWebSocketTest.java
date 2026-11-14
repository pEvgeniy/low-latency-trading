package org.hft.marketdata.binance;

import io.netty.buffer.*;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.*;
import io.netty.handler.codec.http.websocketx.*;
import org.junit.jupiter.api.Test;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

class BinanceWebSocketTest {
    @Test void realClientHandshakeAndWirePingPongCopyPayload()throws Exception{
        var connected=new AtomicInteger();var disconnected=new AtomicInteger();var error=new AtomicReference<Throwable>();var frames=new ArrayList<byte[]>();
        var client=new EmbeddedChannel(new HttpClientCodec(),new HttpObjectAggregator(1024),
                new WebSocketClientProtocolHandler(WebSocketClientProtocolConfig.newBuilder().webSocketUri(URI.create("ws://localhost/stream"))
                        .version(WebSocketVersion.V13).maxFramePayloadLength(1024).build()),new WebSocketFrameAggregator(1024),
                new BinanceWebSocketHandler(1024,connected::incrementAndGet,disconnected::incrementAndGet,frames::add,error::set));
        try{
            StringBuilder request=new StringBuilder();ByteBuf out;while((out=client.readOutbound())!=null){request.append(out.toString(StandardCharsets.US_ASCII));out.release();}
            String key=Arrays.stream(request.toString().split("\r\n")).filter(s->s.toLowerCase(Locale.ROOT).startsWith("sec-websocket-key:"))
                    .map(s->s.substring(s.indexOf(':')+1).trim()).findFirst().orElseThrow();
            String accept=Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key+"258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)));
            var response=Unpooled.copiedBuffer("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: "+accept+"\r\n\r\n",StandardCharsets.US_ASCII);
            client.writeInbound(response);assertEquals(0,response.refCnt());assertEquals(1,connected.get());
            wire(client,new TextWebSocketFrame("{\"hello\":1}"));assertEquals("{\"hello\":1}",new String(frames.getFirst(),StandardCharsets.UTF_8));
            wire(client,new PingWebSocketFrame(Unpooled.wrappedBuffer(new byte[]{1,2,3})));
            var decode=new EmbeddedChannel(new WebSocket13FrameDecoder(true,false,1024));
            try{
                while((out=client.readOutbound())!=null)decode.writeInbound(out);
                WebSocketFrame pong=decode.readInbound();assertInstanceOf(PongWebSocketFrame.class,pong);
                assertEquals(3,pong.content().readableBytes());assertEquals(1,pong.content().readByte());assertEquals(2,pong.content().readByte());assertEquals(3,pong.content().readByte());pong.release();
            }finally{decode.finishAndReleaseAll();}
            wire(client,new CloseWebSocketFrame());client.runPendingTasks();assertNull(error.get());
        }finally{client.finishAndReleaseAll();}
        assertEquals(1,disconnected.get());
    }
    private static void wire(EmbeddedChannel target,WebSocketFrame frame){
        var server=new EmbeddedChannel(new WebSocket13FrameEncoder(false));
        try{server.writeOutbound(frame);ByteBuf bytes;while((bytes=server.readOutbound())!=null)target.writeInbound(bytes);}
        finally{server.finishAndReleaseAll();}
    }
    @Test void fragmentsAggregateOnceAndReleaseReferenceCountedInputs(){
        var frames=new ArrayList<byte[]>();var error=new AtomicReference<Throwable>();
        var channel=new EmbeddedChannel(new WebSocketFrameAggregator(128),new BinanceWebSocketHandler(128,()->{},()->{},frames::add,error::set));
        var first=new TextWebSocketFrame(false,0,"{\"a\":");var last=new ContinuationWebSocketFrame(true,0,"1}");
        try{channel.writeInbound(first);assertTrue(frames.isEmpty());channel.writeInbound(last);assertEquals(1,frames.size());assertEquals("{\"a\":1}",new String(frames.getFirst(),StandardCharsets.UTF_8));assertNull(error.get());}
        finally{channel.finishAndReleaseAll();}
        assertEquals(0,first.refCnt());assertEquals(0,last.refCnt());
    }
    @Test void boundedFramesAndBinaryInputFailClosedWithoutLeaks(){
        for(WebSocketFrame input:List.of(new TextWebSocketFrame("x".repeat(129)),new BinaryWebSocketFrame(Unpooled.wrappedBuffer(new byte[]{1})))){
            var error=new AtomicReference<Throwable>();var channel=new EmbeddedChannel(new BinanceWebSocketHandler(128,()->{},()->{},ignored->fail("unexpected frame"),error::set));
            try{channel.writeInbound(input);assertNotNull(error.get());assertFalse(channel.isActive());assertEquals(0,input.refCnt());}finally{channel.finishAndReleaseAll();}
        }
    }
    @Test void aggregatedFragmentsCannotExceedBound(){
        var error=new AtomicReference<Throwable>();var channel=new EmbeddedChannel(new WebSocketFrameAggregator(8),
                new BinanceWebSocketHandler(8,()->{},()->{},ignored->fail("oversized message"),error::set));
        var a=new TextWebSocketFrame(false,0,"12345");var b=new ContinuationWebSocketFrame(true,0,"67890");
        try{channel.writeInbound(a);channel.writeInbound(b);assertNotNull(error.get());assertFalse(channel.isActive());}finally{channel.finishAndReleaseAll();}
        assertEquals(0,a.refCnt());assertEquals(0,b.refCnt());
    }
    @Test void invalidJsonFailureReleasesFrameAndClosesChannel(){
        var error=new AtomicReference<Throwable>();var parser=new BinanceDepthDecoder(128);
        var channel=new EmbeddedChannel(new BinanceWebSocketHandler(128,()->{},()->{},bytes->parser.update(bytes,Map.of(),0),error::set));
        var frame=new TextWebSocketFrame("{");try{channel.writeInbound(frame);assertNotNull(error.get());assertFalse(channel.isActive());assertEquals(0,frame.refCnt());}finally{channel.finishAndReleaseAll();}
    }
}
