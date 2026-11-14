package org.hft.experiments.netty;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.socket.DatagramPacket;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/** One instance per channel; autoRelease also runs on invalid input and consumer exceptions. */
public final class NettyDatagramHandler extends SimpleChannelInboundHandler<DatagramPacket> {
    private final DatagramDecoder decoder;
    private final AtomicReference<Throwable> failure;

    public NettyDatagramHandler(DatagramDecoder decoder, AtomicReference<Throwable> failure) {
        this.decoder = Objects.requireNonNull(decoder);
        this.failure = Objects.requireNonNull(failure);
    }

    @Override protected void channelRead0(ChannelHandlerContext ctx, DatagramPacket packet) {
        decoder.decode(packet.content());
    }

    @Override public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        failure.compareAndSet(null, cause);
        ctx.close();
    }
}
