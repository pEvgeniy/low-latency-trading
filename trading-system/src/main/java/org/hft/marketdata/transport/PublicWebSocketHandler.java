package org.hft.marketdata.transport;

import io.netty.channel.*;
import io.netty.handler.codec.http.websocketx.*;
import java.util.function.Consumer;

/** Bytes are copied before auto-release; no retained ByteBuf crosses the handler boundary. */
public class PublicWebSocketHandler extends SimpleChannelInboundHandler<WebSocketFrame> {
    private final int maximum;
    private final Runnable connected,disconnected;
    private final Consumer<byte[]> frames;
    private final Consumer<Throwable> failure;
    public PublicWebSocketHandler(int maximum,Runnable connected,Runnable disconnected,Consumer<byte[]> frames,Consumer<Throwable> failure){
        this.maximum=maximum;this.connected=connected;this.disconnected=disconnected;this.frames=frames;this.failure=failure;
    }
    @Override public void userEventTriggered(ChannelHandlerContext ctx,Object event)throws Exception{
        if(event==WebSocketClientProtocolHandler.ClientHandshakeStateEvent.HANDSHAKE_COMPLETE)connected.run();
        else super.userEventTriggered(ctx,event);
    }
    @Override protected void channelRead0(ChannelHandlerContext ctx,WebSocketFrame frame){
        if(frame.content().readableBytes()>maximum)throw new IllegalArgumentException("WebSocket payload exceeds bound");
        if(frame instanceof TextWebSocketFrame){
            var bytes=new byte[frame.content().readableBytes()];frame.content().getBytes(frame.content().readerIndex(),bytes);frames.accept(bytes);
        }else if(frame instanceof PingWebSocketFrame)ctx.writeAndFlush(new PongWebSocketFrame(frame.content().retainedDuplicate()));
        else if(frame instanceof CloseWebSocketFrame)ctx.close();
        else if(!(frame instanceof PongWebSocketFrame))throw new IllegalArgumentException("unexpected WebSocket frame type");
    }
    @Override public void channelInactive(ChannelHandlerContext ctx){disconnected.run();}
    @Override public void channelWritabilityChanged(ChannelHandlerContext ctx){
        if(!ctx.channel().isWritable())exceptionCaught(ctx,new IllegalStateException("WebSocket outbound control buffer full"));
    }
    @Override public void exceptionCaught(ChannelHandlerContext ctx,Throwable cause){failure.accept(cause);ctx.close();}
}
