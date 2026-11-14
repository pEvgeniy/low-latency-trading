package org.hft.experiments.netty;

import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.PooledByteBufAllocator;
import io.netty.channel.Channel;
import io.netty.channel.ChannelOption;
import io.netty.channel.FixedRecvByteBufAllocator;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioDatagramChannel;
import io.netty.channel.socket.SocketProtocolFamily;
import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Connected loopback lab receiver. Decode, sequencing and consumer all run on one EventLoop. */
public final class NettyUdpReceiver implements AutoCloseable {
    private final NioEventLoopGroup group = new NioEventLoopGroup(1);
    public final Channel channel;

    public NettyUdpReceiver(InetSocketAddress peer, int receiveBuffer, DatagramDecoder decoder,
                            AtomicReference<Throwable> failure) throws Exception {
        try {
            channel = new Bootstrap().group(group)
                    .channelFactory(() -> new NioDatagramChannel(SocketProtocolFamily.INET))
                    .option(ChannelOption.ALLOCATOR, PooledByteBufAllocator.DEFAULT)
                    // One spare byte makes all oversized packets invalid, even when truncated.
                    .option(ChannelOption.RCVBUF_ALLOCATOR, new FixedRecvByteBufAllocator(41))
                    .option(ChannelOption.SO_RCVBUF, receiveBuffer)
                    .handler(new NettyDatagramHandler(decoder, failure))
                    .localAddress("127.0.0.1", 0).connect(peer).sync().channel();
        } catch (Throwable ex) {
            group.shutdownGracefully(0, 2, TimeUnit.SECONDS).syncUninterruptibly();
            throw ex;
        }
    }

    @Override public void close() {
        channel.close().syncUninterruptibly();
        group.shutdownGracefully(0, 2, TimeUnit.SECONDS).syncUninterruptibly();
    }
}
