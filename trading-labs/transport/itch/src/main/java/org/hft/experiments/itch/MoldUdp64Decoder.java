package org.hft.experiments.itch;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Nasdaq MoldUDP64 v1.00. Full framing validation, no callbacks or caller-buffer mutations.
 */
public final class MoldUdp64Decoder {
    public static final int HEADER_BYTES = 20;
    public static final int END_OF_SESSION = 0xffff;

    /**
     * Owns its bytes; each reader receives a fresh read-only view, never the caller's storage.
     */
    public static final class MessageBlock {
        private final byte[] bytes;

        private MessageBlock(byte[] bytes) {
            this.bytes = bytes;
        }

        public int length() {
            return bytes.length;
        }

        public ByteBuffer buffer() {
            return ByteBuffer.wrap(bytes).asReadOnlyBuffer();
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof MessageBlock block && Arrays.equals(bytes, block.bytes);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(bytes);
        }
    }

    /**
     * firstSequence retains all unsigned 64 bits; count 0/65535 are control packets.
     */
    public record Packet(String session, long firstSequence, int count, List<MessageBlock> messages) {
        public Packet {
            messages = List.copyOf(messages);
        }

        public boolean heartbeat() {
            return count == 0;
        }

        public boolean endOfSession() {
            return count == END_OF_SESSION;
        }
    }

    public record Request(String session, long firstSequence, int count) {
        public Request {
            requireSession(session);
            if (count <= 0 || count > 0xffff) throw new IllegalArgumentException("request count");
            SessionSequenceTracker.add(firstSequence, count); // Reject unsigned wrap.
        }

        /**
         * Standard 20-byte Request Packet; a response uses normal downstream framing.
         */
        public ByteBuffer encode() {
            var bytes = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.BIG_ENDIAN);
            bytes.put(session.getBytes(StandardCharsets.US_ASCII)).putLong(firstSequence).putShort((short) count);
            return bytes.flip().asReadOnlyBuffer();
        }
    }

    public Packet decode(ByteBuffer input) {
        return decode(input, input.position(), input.remaining());
    }

    /**
     * Offset/length are relative to the input's index zero and bounded by its limit.
     */
    public Packet decode(ByteBuffer input, int offset, int length) {
        ByteBuffer bytes = region(input, offset, length);
        if (bytes.remaining() < HEADER_BYTES) throw new IllegalArgumentException("truncated MoldUDP64 header");
        String session = session(bytes);
        long sequence = bytes.getLong();
        int count = Short.toUnsignedInt(bytes.getShort());
        List<MessageBlock> messages = new ArrayList<>();
        if (count != END_OF_SESSION) {
            for (int i = 0; i < count; i++) {
                if (bytes.remaining() < 2) throw new IllegalArgumentException("truncated block length " + i);
                int messageLength = Short.toUnsignedInt(bytes.getShort());
                if (messageLength > bytes.remaining()) throw new IllegalArgumentException("truncated block " + i);
                byte[] message = new byte[messageLength];
                bytes.get(message);
                messages.add(new MessageBlock(message));
            }
        }
        if (bytes.hasRemaining()) throw new IllegalArgumentException("trailing MoldUDP64 bytes");
        return new Packet(session, sequence, count, messages);
    }

    public Request decodeRequest(ByteBuffer input) {
        ByteBuffer bytes = region(input, input.position(), input.remaining());
        if (bytes.remaining() != HEADER_BYTES) throw new IllegalArgumentException("Request Packet must be 20 bytes");
        return new Request(session(bytes), bytes.getLong(), Short.toUnsignedInt(bytes.getShort()));
    }

    static ByteBuffer region(ByteBuffer input, int offset, int length) {
        Objects.requireNonNull(input, "input");
        if (offset < 0 || length < 0 || offset > input.limit() || length > input.limit() - offset) {
            throw new IllegalArgumentException("buffer region outside limit");
        }
        return input.slice(offset, length).order(ByteOrder.BIG_ENDIAN);
    }

    private static String session(ByteBuffer bytes) {
        byte[] id = new byte[10];
        bytes.get(id);
        String session = new String(id, StandardCharsets.US_ASCII);
        requireSession(session);
        return session;
    }

    static void requireSession(String session) {
        Objects.requireNonNull(session, "session");
        if (session.length() != 10 || session.chars().anyMatch(c -> c < 32 || c > 126)) {
            throw new IllegalArgumentException("session must be exactly 10 printable ASCII bytes");
        }
    }
}
