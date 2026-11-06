package org.hft.examples.nio;

import org.hft.examples.nio.MarketDataCodec.ReceivedAdd;

import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.function.Consumer;

/**
 * Accept one connection, process it on one thread, exit at EOF.
 */
public final class TcpReceiver {
    public static void main(String[] args) throws IOException {
        try (ServerSocketChannel server = ServerSocketChannel.open()) {
            server.bind(new InetSocketAddress("127.0.0.1", 9002));
            System.out.println("TCP waiting for one connection on 127.0.0.1:9002");

            // Accept blocks only during startup. Reads below use nonblocking mode + Selector.
            try (SocketChannel channel = server.accept(); Selector selector = Selector.open()) {
                channel.configureBlocking(false);
                channel.register(selector, SelectionKey.OP_READ);
                ByteBuffer buffer = ByteBuffer.allocateDirect(4096);
                Consumer<ReceivedAdd> handler = message -> System.out.println(message);

                while (!Thread.currentThread().isInterrupted()) {
                    selector.select();
                    var keys = selector.selectedKeys().iterator();
                    while (keys.hasNext()) {
                        SelectionKey key = keys.next();
                        keys.remove();
                        if (key.isReadable() && !readAvailable(channel, buffer, handler)) return;
                    }
                }
            }
        }
    }

    static boolean readAvailable(SocketChannel channel, ByteBuffer buffer, Consumer<ReceivedAdd> handler)
            throws IOException {
        while (true) {
            int bytesRead = channel.read(buffer);
            if (bytesRead == 0) return true; // No bytes now; wait for the next readiness.
            if (bytesRead == -1) {
                if (buffer.position() != 0) throw new EOFException("TCP closed in the middle of a frame");
                return false; // Clean EOF at a frame boundary.
            }
            // A read can contain part of a frame, one frame, or several frames.
            TcpFrames.decodeAvailable(buffer, handler);
        }
    }
}
