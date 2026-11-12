package org.hft.examples.nio;

import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.ArrayList;
import org.hft.experiments.orderbook.BookEvent;
import org.hft.experiments.orderbook.Side;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class NioExamplesTest {
    @Test void decoderReadsAllFieldsAtCurrentPosition() throws Exception {
        ByteBuffer input = ByteBuffer.allocateDirect(50);
        input.position(3);
        input.putLong(7).putLong(Long.MIN_VALUE).putLong(Long.MAX_VALUE).putLong(123_456)
                .putInt(Integer.MAX_VALUE).put((byte) 1).put((byte) 1).putShort((short) 0);
        input.flip().position(3);
        var message = MarketDataCodec.decode(input);
        assertEquals(7, message.sequence());
        assertEquals(Long.MIN_VALUE, message.timestamp());
        assertEquals(new BookEvent.Add(Long.MAX_VALUE, Side.BUY, 123_456, Integer.MAX_VALUE), message.event());
        assertEquals(43, input.position());
    }

    @Test void invalidBodiesAreRejected() {
        for (int offset : new int[]{0, 16, 24, 32, 36, 37, 38}) {
            ByteBuffer body = ExampleSender.addBody(1);
            if (offset <= 24) body.putLong(offset, 0);
            else if (offset == 32) body.putInt(offset, 0);
            else if (offset == 38) body.putShort(offset, (short) 1);
            else body.put(offset, (byte) 0);
            assertThrows(IOException.class, () -> MarketDataCodec.decode(body));
        }
        assertThrows(IOException.class, () -> MarketDataCodec.decode(ByteBuffer.allocate(39)));
    }

    @Test void tcpHandlesEverySplitAndCoalescedFrames() throws Exception {
        ByteBuffer frames = twoFrames();
        for (int split = 0; split <= frames.limit(); split++) {
            ByteBuffer input = ByteBuffer.allocate(4096);
            var messages = new ArrayList<MarketDataCodec.ReceivedAdd>();
            input.put(frames.slice(0, split));
            TcpFrames.decodeAvailable(input, messages::add);
            input.put(frames.slice(split, frames.limit() - split));
            TcpFrames.decodeAvailable(input, messages::add);
            assertEquals(2, messages.size(), "split=" + split);
            assertEquals(new BookEvent.Add(1, Side.SELL, 10_001, 10), messages.get(0).event());
            assertEquals(new BookEvent.Add(2, Side.BUY, 10_002, 10), messages.get(1).event());
            assertEquals(0, input.position()); // No partial frame left.
            assertEquals(input.capacity(), input.limit()); // Write mode restored.
        }
    }

    @Test void tcpPreservesPartialHeaderAndBodyWhenBytesArriveOneAtATime() throws Exception {
        ByteBuffer frames = twoFrames();
        ByteBuffer input = ByteBuffer.allocate(4096);
        var messages = new ArrayList<MarketDataCodec.ReceivedAdd>();
        while (frames.hasRemaining()) {
            input.put(frames.get());
            TcpFrames.decodeAvailable(input, messages::add);
        }
        assertEquals(2, messages.size());
        assertEquals(0, input.position());
    }

    @Test void tcpRejectsInvalidLengthBeforeCallback() {
        for (int length : new int[]{-1, 0, 39, 41, Integer.MAX_VALUE}) {
            ByteBuffer input = ByteBuffer.allocate(4096).putInt(length);
            assertThrows(IOException.class, () -> TcpFrames.decodeAvailable(input,
                    ignored -> fail("Invalid frame must not reach the handler")));
        }
    }

    @Test void tcpLoopbackDistinguishesCleanAndTruncatedEof() throws Exception {
        for (int bytes : new int[]{0, 1, 4, 43, 88}) {
            try (ServerSocketChannel server = ServerSocketChannel.open()) {
                server.bind(new InetSocketAddress("127.0.0.1", 0));
                try (SocketChannel sender = SocketChannel.open(server.getLocalAddress());
                     SocketChannel receiver = server.accept(); Selector selector = Selector.open()) {
                    receiver.configureBlocking(false);
                    receiver.register(selector, SelectionKey.OP_READ);
                    ByteBuffer output = twoFrames().limit(bytes);
                    while (output.hasRemaining()) sender.write(output);
                    sender.shutdownOutput();
                    ByteBuffer input = ByteBuffer.allocateDirect(4096);
                    var messages = new ArrayList<MarketDataCodec.ReceivedAdd>();
                    if (bytes == 0 || bytes == 88) {
                        boolean open = true;
                        while (open) {
                            assertTrue(selector.select(2000) > 0);
                            selector.selectedKeys().clear();
                            open = TcpReceiver.readAvailable(receiver, input, messages::add);
                        }
                        assertEquals(bytes == 0 ? 0 : 2, messages.size());
                    } else {
                        assertThrows(EOFException.class, () -> {
                            while (true) {
                                assertTrue(selector.select(2000) > 0);
                                selector.selectedKeys().clear();
                                if (!TcpReceiver.readAvailable(receiver, input, messages::add)) fail("Expected truncated EOF");
                            }
                        });
                        assertTrue(messages.isEmpty());
                    }
                }
            }
        }
    }

    @Test void udpLoopbackUsesDatagramBoundariesAndRejectsTruncation() throws Exception {
        try (DatagramChannel receiver = DatagramChannel.open(); DatagramChannel sender = DatagramChannel.open();
             Selector selector = Selector.open()) {
            receiver.bind(new InetSocketAddress("127.0.0.1", 0));
            receiver.configureBlocking(false);
            receiver.register(selector, SelectionKey.OP_READ);
            var messages = new ArrayList<MarketDataCodec.ReceivedAdd>();
            ByteBuffer input = ByteBuffer.allocateDirect(41);
            sender.send(ExampleSender.addBody(1), receiver.getLocalAddress());
            assertTrue(selector.select(2000) > 0);
            selector.selectedKeys().clear();
            UdpReceiver.drain(receiver, input, messages::add);
            assertEquals(1, messages.size());
            assertEquals(new BookEvent.Add(1, Side.SELL, 10_001, 10), messages.getFirst().event());
            // Reusing the receive buffer does not affect the detached event above.
            for (int size : new int[]{0, 39, 41, 80}) {
                sender.send(ByteBuffer.allocate(size), receiver.getLocalAddress());
                assertTrue(selector.select(2000) > 0);
                selector.selectedKeys().clear();
                assertThrows(IOException.class, () -> UdpReceiver.drain(receiver, input, messages::add));
            }
            assertEquals(1, messages.size());
        }
    }

    private static ByteBuffer twoFrames() {
        return ByteBuffer.allocate(88).putInt(40).put(ExampleSender.addBody(1))
                .putInt(40).put(ExampleSender.addBody(2)).flip();
    }
}
