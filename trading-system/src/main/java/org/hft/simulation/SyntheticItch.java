package org.hft.simulation;

import org.hft.orderbook.BookEvent;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Synthetic normalized matching-to-ITCH publication. No licensed feed, full protocol encoder or transport. */
public final class SyntheticItch {
    public record Packet(String session, long sequence, int count, List<Byte> bytes) {
        public Packet { bytes = List.copyOf(bytes); }
        ByteBuffer buffer() { var b = ByteBuffer.allocate(bytes.size()); bytes.forEach(b::put); return b.flip(); }
    }
    static Packet packet(String session, long sequence, byte[] message) {
        var b = ByteBuffer.allocate(20 + (message == null ? 0 : 2 + message.length));
        b.put(session.getBytes(StandardCharsets.US_ASCII)).putLong(sequence).putShort((short)(message == null ? 0 : 1));
        if (message != null) b.putShort((short)message.length).put(message);
        return wrap(session, sequence, message == null ? 0 : 1, b.array());
    }
    static Packet end(String session, long next) {
        var p = packet(session, next, null); var b = p.buffer(); b.putShort(18, (short)0xffff);
        return wrap(session, next, 0xffff, b.array());
    }
    private static Packet wrap(String session, long sequence, int count, byte[] bytes) {
        var list = new ArrayList<Byte>(bytes.length); for (byte b : bytes) list.add(b);
        return new Packet(session, sequence, count, list);
    }
    static byte[] encode(BookEvent event, int locate, long match) {
        return switch (event) {
            case BookEvent.Add a -> header('A', locate, 36).putLong(a.orderId()).put((byte)(a.side() == org.hft.orderbook.Side.BUY ? 'B' : 'S'))
                    .putInt(u32(a.quantity())).put("TEST    ".getBytes(StandardCharsets.US_ASCII)).putInt(u32(a.priceTicks())).array();
            case BookEvent.Execute e -> header('E', locate, 31).putLong(e.orderId()).putInt(u32(e.quantity())).putLong(match).array();
            case BookEvent.CancelPartial c -> header('X', locate, 23).putLong(c.orderId()).putInt(u32(c.quantity())).array();
            case BookEvent.Delete d -> header('D', locate, 19).putLong(d.orderId()).array();
            case BookEvent.Replace r -> throw new IllegalArgumentException("matching adapter publishes delete/rest/add for priority-changing Replace");
        };
    }
    private static int u32(long v) { if (v < 1 || v > 0xffff_ffffL) throw new IllegalArgumentException("synthetic ITCH uint32"); return (int)v; }
    private static ByteBuffer header(char type, int locate, int length) {
        return ByteBuffer.allocate(length).put((byte)type).putShort((short)locate).putShort((short)0).put(new byte[6]);
    }
}
