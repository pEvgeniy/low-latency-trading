package org.hft.simulation;

import org.hft.matching.MatchingOrder;
import org.hft.orderbook.*;
import org.hft.orders.*;
import java.io.*;
import java.math.BigDecimal;
import java.util.*;

/** Versioned lab wire. Encoding/decoding allocations are deliberately part of IPC cost.
 * Complete Aeron messages only; FragmentAssembler handles transport fragmentation.
 */
final class BenchmarkWire {
    private static final int VERSION = 1, MAX_ITEMS = 2_000_000;
    interface Writer { void write(DataOutputStream out) throws IOException; }
    static byte[] encode(Writer writer) {
        try {
            var bytes = new ByteArrayOutputStream();
            var out = new DataOutputStream(bytes); out.writeInt(VERSION); writer.write(out); out.flush(); return bytes.toByteArray();
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }
    static DataInputStream input(byte[] bytes) throws IOException {
        var in = new DataInputStream(new ByteArrayInputStream(bytes));
        if (in.readInt() != VERSION) throw new IOException("wire version"); return in;
    }
    static void end(DataInputStream in) throws IOException { if (in.available() != 0) throw new IOException("trailing bytes"); }
    static int count(DataInputStream in) throws IOException {
        int n = in.readInt(); if (n < 0 || n > MAX_ITEMS) throw new IOException("length"); return n;
    }
    static byte[] request(BenchmarkExchange.Request r) {
        return encode(out -> {
            out.writeLong(r.id()); out.writeLong(r.externalIndex());
            switch (r.order()) {
                case null -> out.writeByte(0);
                case OrderCommand.New n -> { out.writeByte(1); out.writeUTF(n.requestId()); out.writeUTF(n.symbol()); out.writeUTF(n.side().name()); out.writeLong(n.quantity()); out.writeUTF(n.price().toPlainString()); }
                case OrderCommand.Cancel c -> { out.writeByte(2); out.writeUTF(c.requestId()); out.writeUTF(c.rootId()); }
                case OrderCommand.Replace rpl -> { out.writeByte(3); out.writeUTF(rpl.requestId()); out.writeUTF(rpl.rootId()); out.writeLong(rpl.quantity()); out.writeUTF(rpl.price().toPlainString()); }
            }
        });
    }
    static BenchmarkExchange.Request request(byte[] bytes) throws IOException {
        var in = input(bytes); long id = in.readLong(), external = in.readLong();
        OrderCommand order = switch (in.readByte()) {
            case 0 -> null;
            case 1 -> new OrderCommand.New(in.readUTF(), in.readUTF(), OwnOrder.Side.valueOf(in.readUTF()), in.readLong(), new BigDecimal(in.readUTF()));
            case 2 -> new OrderCommand.Cancel(in.readUTF(), in.readUTF());
            case 3 -> new OrderCommand.Replace(in.readUTF(), in.readUTF(), in.readLong(), new BigDecimal(in.readUTF()));
            default -> throw new IOException("command tag");
        };
        end(in); return new BenchmarkExchange.Request(id, 0, external, order);
    }
    static byte[] response(BenchmarkExchange.Response r) {
        return encode(out -> {
            out.writeLong(r.id()); out.writeLong(r.matchingNanos()); out.writeInt(r.publications().size());
            for (var p : r.publications()) {
                out.writeLong(p.batchId()); out.writeInt(p.market().size());
                for (var m : p.market()) {
                    out.writeUTF(m.session()); out.writeLong(m.sequence()); out.writeInt(m.count()); out.writeInt(m.bytes().size());
                    for (byte b : m.bytes()) out.writeByte(b);
                }
                out.writeInt(p.own().size());
                for (var own : p.own()) {
                    out.writeLong(own.sequence()); var u = own.update();
                    out.writeUTF(u.eventId()); out.writeUTF(u.kind().name()); out.writeUTF(u.clOrdId()); out.writeUTF(u.origClOrdId());
                    out.writeUTF(u.exchangeOrderId()); out.writeUTF(u.symbol()); out.writeUTF(u.side().name());
                    out.writeLong(u.quantity()); out.writeUTF(u.price().toPlainString()); out.writeBoolean(u.dead());
                }
            }
        });
    }
    static BenchmarkExchange.Response response(byte[] bytes) throws IOException {
        var in = input(bytes); long id = in.readLong(), matching = in.readLong();
        var publications = new ArrayList<SimulatedExchange.Publication>(); int pn = count(in);
        for (int p = 0; p < pn; p++) {
            long batch = in.readLong(); var market = new ArrayList<SyntheticItch.Packet>(); int mn = count(in);
            for (int m = 0; m < mn; m++) {
                String session = in.readUTF(); long seq = in.readLong(); int messages = in.readInt(), n = count(in);
                var payload = new ArrayList<Byte>(n); for (int i = 0; i < n; i++) payload.add(in.readByte());
                market.add(new SyntheticItch.Packet(session, seq, messages, payload));
            }
            var own = new ArrayList<SimulatedExchange.OwnDelivery>(); int on = count(in);
            for (int o = 0; o < on; o++) own.add(new SimulatedExchange.OwnDelivery(in.readLong(),
                    new OrderUpdate(in.readUTF(), OrderUpdate.Kind.valueOf(in.readUTF()), in.readUTF(), in.readUTF(), in.readUTF(), in.readUTF(),
                            OwnOrder.Side.valueOf(in.readUTF()), in.readLong(), new BigDecimal(in.readUTF()), in.readBoolean())));
            publications.add(new SimulatedExchange.Publication(batch, market, own));
        }
        end(in); return new BenchmarkExchange.Response(id, -1, matching, List.copyOf(publications));
    }
    static byte[] authority(BenchmarkExchange.Authority a) {
        return encode(out -> {
            for (var side : List.of(a.book().bids(), a.book().asks())) {
                out.writeInt(side.size());
                for (var level : side) {
                    out.writeLong(level.priceTicks()); out.writeLong(level.totalQuantity()); out.writeInt(level.orders().size());
                    for (var o : level.orders()) { out.writeLong(o.orderId()); out.writeUTF(o.side().name()); out.writeLong(o.priceTicks()); out.writeLong(o.remainingQuantity()); }
                }
            }
            out.writeInt(a.orders().size());
            for (var o : a.orders()) {
                out.writeLong(o.orderId()); out.writeUTF(o.participant()); out.writeUTF(o.rootRequestId()); out.writeUTF(o.clientRequestId());
                out.writeUTF(o.side().name()); out.writeLong(o.priceTicks()); out.writeLong(o.totalQuantity()); out.writeLong(o.cumQuantity()); out.writeLong(o.remainingQuantity()); out.writeLong(o.priority());
            }
            out.writeInt(a.executions().size());
            for (var e : a.executions()) { out.writeLong(e.tradeId()); out.writeLong(e.orderId()); out.writeUTF(e.side().name()); out.writeLong(e.quantity()); out.writeLong(e.priceTicks()); }
        });
    }
    static BenchmarkExchange.Authority authority(byte[] bytes) throws IOException {
        var in = input(bytes); var sides = new ArrayList<List<BookSnapshot.Level>>();
        for (int s = 0; s < 2; s++) {
            var levels = new ArrayList<BookSnapshot.Level>(); int ln = count(in);
            for (int l = 0; l < ln; l++) {
                long price = in.readLong(), total = in.readLong(); int n = count(in); var orders = new ArrayList<Order>();
                for (int o = 0; o < n; o++) orders.add(new Order(in.readLong(), Side.valueOf(in.readUTF()), in.readLong(), in.readLong()));
                levels.add(new BookSnapshot.Level(price, total, orders));
            }
            sides.add(List.copyOf(levels));
        }
        var own = new ArrayList<MatchingOrder>(); int on = count(in);
        for (int o = 0; o < on; o++) own.add(new MatchingOrder(in.readLong(), in.readUTF(), in.readUTF(), in.readUTF(), MatchingOrder.Side.valueOf(in.readUTF()),
                in.readLong(), in.readLong(), in.readLong(), in.readLong(), in.readLong()));
        var exec = new ArrayList<SimulatedExchange.Execution>(); int en = count(in);
        for (int e = 0; e < en; e++) exec.add(new SimulatedExchange.Execution(in.readLong(), in.readLong(), MatchingOrder.Side.valueOf(in.readUTF()), in.readLong(), in.readLong()));
        end(in); return new BenchmarkExchange.Authority(new BookSnapshot(sides.get(0), sides.get(1)), List.copyOf(own), List.copyOf(exec));
    }
}
