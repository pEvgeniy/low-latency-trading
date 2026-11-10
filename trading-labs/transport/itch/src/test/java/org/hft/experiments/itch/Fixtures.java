package org.hft.experiments.itch;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Synthetic bytes, independent test encoder; no licensed market data or production encoder. */
final class Fixtures {
    static final String SESSION = "TEST000001";
    static final int TARGET = 7;

    static ByteBuffer packet(long first, byte[]... messages) { return packet(SESSION, first, messages); }

    static ByteBuffer packet(String session, long first, byte[]... messages) {
        int size = 20;
        for (byte[] message : messages) size += 2 + message.length;
        var packet = ByteBuffer.allocate(size);
        packet.put(session.getBytes(StandardCharsets.US_ASCII)).putLong(first).putShort((short) messages.length);
        for (byte[] message : messages) packet.putShort((short) message.length).put(message);
        return packet.flip();
    }

    static ByteBuffer heartbeat(long next) { return packet(next); }
    static ByteBuffer end(long next) { return heartbeat(next).putShort(18, (short) 0xffff); }

    private static ByteBuffer header(char type, int locate, int length) {
        var message = ByteBuffer.allocate(length);
        message.put((byte) type).putShort((short) locate).putShort((short) 123);
        // Six-byte nanoseconds since midnight; deliberately not a 64-bit timestamp.
        message.put(new byte[]{0, 1, 2, 3, 4, 5});
        return message;
    }

    static byte[] add(char type, int locate, long id, char side, long price, long quantity) {
        var bytes = header(type, locate, type == 'F' ? 40 : 36);
        bytes.putLong(id).put((byte) side).putInt((int) quantity)
                .put("TEST    ".getBytes(StandardCharsets.US_ASCII)).putInt((int) price);
        if (type == 'F') bytes.put("ABCD".getBytes(StandardCharsets.US_ASCII));
        return bytes.array();
    }

    static byte[] add(long id, char side, long price, long quantity) {
        return add('A', TARGET, id, side, price, quantity);
    }

    static byte[] execute(char type, int locate, long id, long quantity, char printable, long executionPrice) {
        var bytes = header(type, locate, type == 'C' ? 36 : 31);
        bytes.putLong(id).putInt((int) quantity).putLong(9876);
        if (type == 'C') bytes.put((byte) printable).putInt((int) executionPrice);
        return bytes.array();
    }

    static byte[] execute(long id, long quantity) { return execute('E', TARGET, id, quantity, '\0', 0); }
    static byte[] cancel(long id, long quantity) {
        return header('X', TARGET, 23).putLong(id).putInt((int) quantity).array();
    }
    static byte[] delete(long id) { return header('D', TARGET, 19).putLong(id).array(); }
    static byte[] replace(long oldId, long newId, long price, long quantity) {
        return header('U', TARGET, 35).putLong(oldId).putLong(newId).putInt((int) quantity)
                .putInt((int) price).array();
    }
    static byte[] systemEvent() { return header('S', 0, 12).put((byte) 'O').array(); }
    static byte[] directory() {
        byte[] bytes = header('R', TARGET, 39).array();
        Arrays.fill(bytes, 11, bytes.length, (byte) ' ');
        return bytes;
    }

    static ItchFeedHandler receiver() { return receiver(16, 4096); }
    static ItchFeedHandler receiver(int maxMessages, long maxBytes) {
        return new ItchFeedHandler(SESSION, 1, TARGET, 1, maxMessages, maxBytes);
    }

    static ByteBuffer p1() { return packet(1, add(1, 'B', 100, 60), add(2, 'S', 101, 30)); }
    static ByteBuffer p2() { return packet(3, add(3, 'B', 100, 40), execute(2, 10)); }
    static ByteBuffer p3() { return packet(5, delete(1)); }
}
