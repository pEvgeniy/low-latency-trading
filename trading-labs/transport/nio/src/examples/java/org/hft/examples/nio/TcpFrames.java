package org.hft.examples.nio;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.function.Consumer;
import org.hft.examples.nio.MarketDataCodec.ReceivedAdd;

/** TCP wire format: [bodyLength:int=40][ADD body:40 bytes], BIG_ENDIAN. */
final class TcpFrames {
    private TcpFrames() {}

    /** Input buffer starts and ends in write mode; partial frame survives the call. */
    static void decodeAvailable(ByteBuffer buffer, Consumer<ReceivedAdd> handler) throws IOException {
        buffer.flip();
        while (buffer.remaining() >= Integer.BYTES) {
            buffer.mark(); // Remember where this frame's header begins.
            int bodyLength = buffer.getInt();
            if (bodyLength != MarketDataCodec.MESSAGE_BYTES) {
                throw new IOException("TCP body length must be 40");
            }
            if (buffer.remaining() < bodyLength) {
                buffer.reset(); // Preserve the header together with its incomplete body.
                break;
            }
            handler.accept(MarketDataCodec.decode(buffer));
        }
        // Move unread bytes to the start. Next read appends after this partial frame.
        buffer.compact();
    }
}
