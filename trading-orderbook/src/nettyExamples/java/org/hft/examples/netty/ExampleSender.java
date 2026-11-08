package org.hft.examples.netty;

import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.PooledByteBufAllocator;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelOption;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.DatagramPacket;
import io.netty.channel.socket.SocketProtocolFamily;
import io.netty.channel.socket.nio.NioDatagramChannel;
import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;

/** Sends three synthetic ADD datagrams with Netty, then shuts down its EventLoop. */
public final class ExampleSender {
    public static void main(String[] args) throws InterruptedException {
        var group = new NioEventLoopGroup(1);
        try {
            var channel = new Bootstrap()
                    .group(group)
                    .channelFactory(() -> new NioDatagramChannel(SocketProtocolFamily.INET))
                    .option(ChannelOption.ALLOCATOR, PooledByteBufAllocator.DEFAULT)
                    .handler(new ChannelInboundHandlerAdapter())
                    .bind("127.0.0.1", 0).sync().channel();
            var target = new InetSocketAddress("127.0.0.1", 9003);

            for (int sequence = 1; sequence <= 3; sequence++) {
                ByteBuf body = channel.alloc().buffer(MarketDataCodec.MESSAGE_BYTES);
                body.writeLong(sequence);
                body.writeLong(System.nanoTime());
                body.writeLong(sequence); // orderId
                body.writeLong(10_000L + sequence); // priceTicks
                body.writeInt(10); // quantity
                body.writeByte(MarketDataCodec.ADD);
                body.writeByte(sequence % 2 == 0 ? MarketDataCodec.BUY : MarketDataCodec.SELL);
                body.writeShort(0); // reserved

                // writeAndFlush transfers ownership to Netty, including failed asynchronous writes.
                // Do not release or modify body after this call. sync waits only on the main thread.
                channel.writeAndFlush(new DatagramPacket(body, target)).sync();
            }
            channel.close().sync();
        } finally {
            group.shutdownGracefully(0, 2, TimeUnit.SECONDS).syncUninterruptibly();
        }
    }
}
