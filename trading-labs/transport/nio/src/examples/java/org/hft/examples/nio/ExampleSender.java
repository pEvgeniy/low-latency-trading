package org.hft.examples.nio;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SocketChannel;

/** Blocking sender keeps the focus on the receivers. Sends three synthetic ADDs. */
public final class ExampleSender {
    public static void main(String[] args) throws IOException {
        if (args.length != 1 || !(args[0].equals("udp") || args[0].equals("tcp"))) {
            throw new IllegalArgumentException("Usage: ExampleSender udp|tcp");
        }
        if (args[0].equals("udp")) {
            try (DatagramChannel channel = DatagramChannel.open()) {
                var target = new InetSocketAddress("127.0.0.1", 9001);
                for (int sequence = 1; sequence <= 3; sequence++) {
                    ByteBuffer body = addBody(sequence);
                    if (channel.send(body, target) != MarketDataCodec.MESSAGE_BYTES) {
                        throw new IOException("Datagram was not sent in full");
                    }
                }
            }
        } else {
            try (SocketChannel channel = SocketChannel.open(new InetSocketAddress("127.0.0.1", 9002))) {
                for (int sequence = 1; sequence <= 3; sequence++) {
                    ByteBuffer frame = ByteBuffer.allocate(Integer.BYTES + MarketDataCodec.MESSAGE_BYTES);
                    frame.putInt(MarketDataCodec.MESSAGE_BYTES).put(addBody(sequence)).flip();
                    while (frame.hasRemaining()) channel.write(frame); // TCP writes may be partial.
                }
            } // Closing the sender produces EOF at the receiver.
        }
    }

    static ByteBuffer addBody(int sequence) {
        ByteBuffer body = ByteBuffer.allocate(MarketDataCodec.MESSAGE_BYTES);
        body.putLong(sequence);
        body.putLong(System.nanoTime()); // Sender clock sample, not a measured latency.
        body.putLong(sequence); // orderId
        body.putLong(10_000L + sequence); // priceTicks
        body.putInt(10); // quantity
        body.put((byte) 1); // ADD
        body.put(sequence % 2 == 0 ? (byte) 1 : (byte) 2); // BUY / SELL
        body.putShort((short) 0); // reserved
        return body.flip();
    }
}
