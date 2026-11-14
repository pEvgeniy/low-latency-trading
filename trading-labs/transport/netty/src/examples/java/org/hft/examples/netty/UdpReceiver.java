package org.hft.examples.netty;

import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.PooledByteBufAllocator;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOption;
import io.netty.channel.FixedRecvByteBufAllocator;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.DatagramPacket;
import io.netty.channel.socket.SocketProtocolFamily;
import io.netty.channel.socket.nio.NioDatagramChannel;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/** Run first, then ExampleSender. Stop with Ctrl+C. */
public final class UdpReceiver {
    public static void main(String[] args) throws InterruptedException {
        var group = new NioEventLoopGroup(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() ->
                group.shutdownGracefully(0, 2, TimeUnit.SECONDS).syncUninterruptibly()));

        AddConsumer consumer = (sequence, timestamp, orderId, priceTicks, quantity, side) ->
                System.out.printf("ADD sequence=%d orderId=%d side=%s priceTicks=%d quantity=%d%n",
                        sequence, orderId, side == MarketDataCodec.BUY ? "BUY" : "SELL", priceTicks, quantity);
        try {
            var channel = new Bootstrap()
                    .group(group)
                    .channelFactory(() -> new NioDatagramChannel(SocketProtocolFamily.INET))
                    .option(ChannelOption.ALLOCATOR, PooledByteBufAllocator.DEFAULT)
                    // A truncated oversized packet must not look like a valid 40-byte body.
                    .option(ChannelOption.RCVBUF_ALLOCATOR,
                            new FixedRecvByteBufAllocator(MarketDataCodec.MESSAGE_BYTES + 1))
                    .handler(new AddHandler(consumer))
                    .bind("127.0.0.1", 9003).sync().channel();

            System.out.println("Netty UDP listening on 127.0.0.1:9003");
            channel.closeFuture().sync(); // Main waits; the EventLoop performs I/O and callbacks.
        } finally {
            group.shutdownGracefully(0, 2, TimeUnit.SECONDS).syncUninterruptibly();
        }
    }

    static final class AddHandler extends SimpleChannelInboundHandler<DatagramPacket> {
        private final AddConsumer consumer;

        AddHandler(AddConsumer consumer) { this.consumer = Objects.requireNonNull(consumer); }

        @Override protected void channelRead0(ChannelHandlerContext ctx, DatagramPacket packet) throws Exception {
            MarketDataCodec.decode(packet.content(), consumer);
            // autoRelease frees the packet and its ByteBuf after this method, also on exception.
            // Do not release it here or keep it in the consumer.
        }

        @Override public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            System.err.println("UDP receiver stopped: " + cause);
            ctx.close(); // Invalid input or consumer failure terminates this small example.
        }
    }
}
