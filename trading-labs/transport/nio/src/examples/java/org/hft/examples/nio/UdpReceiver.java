package org.hft.examples.nio;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.util.function.Consumer;
import org.hft.examples.nio.MarketDataCodec.ReceivedAdd;

/** One event-loop thread owns channel, buffer and handler calls. Stop with Ctrl+C. */
public final class UdpReceiver {
    public static void main(String[] args) throws IOException {
        try (DatagramChannel channel = DatagramChannel.open(); Selector selector = Selector.open()) {
            channel.bind(new InetSocketAddress("127.0.0.1", 9001));
            channel.configureBlocking(false);
            channel.register(selector, SelectionKey.OP_READ);

            // One extra byte lets us detect an oversized (possibly truncated) datagram.
            ByteBuffer buffer = ByteBuffer.allocateDirect(MarketDataCodec.MESSAGE_BYTES + 1);
            Consumer<ReceivedAdd> handler = message -> System.out.println(message);
            System.out.println("UDP listening on 127.0.0.1:9001");

            while (!Thread.currentThread().isInterrupted()) {
                selector.select(); // Sleep until readiness; readiness is not a decoded message.
                var keys = selector.selectedKeys().iterator();
                while (keys.hasNext()) {
                    SelectionKey key = keys.next();
                    keys.remove(); // Remove processed readiness, not the channel registration.
                    if (key.isReadable()) drain(channel, buffer, handler);
                }
            }
        }
    }

    static void drain(DatagramChannel channel, ByteBuffer buffer, Consumer<ReceivedAdd> handler)
            throws IOException {
        while (true) {
            buffer.clear(); // Write mode: position=0, limit=capacity.
            if (channel.receive(buffer) == null) return; // Socket currently drained.
            buffer.flip(); // Read mode: position=0, limit=received bytes.

            // UDP preserves datagram boundaries. Never assemble several datagrams into a frame.
            if (buffer.remaining() != MarketDataCodec.MESSAGE_BYTES) {
                throw new IOException("UDP datagram must contain exactly 40 bytes");
            }
            handler.accept(MarketDataCodec.decode(buffer));
        }
    }
}
