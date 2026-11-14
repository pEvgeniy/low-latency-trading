package org.hft.engine;

import org.hft.simulation.SimulatedExchange;
import org.hft.simulation.SyntheticItch;

import org.hft.matching.MatchingCommand;
import org.hft.matching.MatchingOrder;
import org.hft.orders.ExecutionJournal;
import org.hft.orders.OrderCommand;
import org.hft.orders.OrderUpdate;
import org.hft.orders.OwnOrder;
import org.hft.risk.OrderGateway;
import java.io.*;
import java.lang.reflect.RecordComponent;
import java.math.BigDecimal;
import java.nio.file.*;
import java.util.*;
import java.util.zip.CRC32;

/** Writer-thread-only disk codec. Versioned CRC frames, explicit allowlist; no Java deserialization.
 * A clean footer proves complete drain/close, not fsync durability or crash-safe dispatch. */
final class EngineJournal {
    record Entry(long sequence, long nanos, EngineEvent event, List<EngineState.Dispatch> dispatches, boolean failed) {
        Entry { dispatches = List.copyOf(dispatches); }
    }
    record History(List<Entry> entries, boolean clean, String checksum) {
        History { entries = List.copyOf(entries); }
    }
    private static final int MAGIC = 0x4c4c5435, VERSION = 1, MAX_FRAME = 16 * 1024 * 1024;
    private static final Map<String, Class<?>> TYPES = new HashMap<>();
    static {
        for (Class<?> c : List.of(Entry.class, EngineState.Dispatch.class,
                EngineEvent.Control.class, EngineEvent.Market.class, EngineEvent.Own.class, EngineEvent.External.class, EngineEvent.Recovery.class,
                EngineWire.Command.class, EngineWire.External.class, EngineWire.Recover.class,
                SyntheticItch.Packet.class, SimulatedExchange.OwnDelivery.class, ExecutionJournal.Reconciliation.class,
                OrderUpdate.class, OrderCommand.New.class, OrderCommand.Cancel.class, OrderCommand.Replace.class,
                MatchingCommand.NewOrder.class, MatchingCommand.CancelOrder.class, MatchingCommand.ReplaceOrder.class,
                EngineEvent.Action.class, OrderGateway.Outcome.class, OwnOrder.Side.class, OwnOrder.Status.class,
                OrderUpdate.Kind.class, MatchingOrder.Side.class)) TYPES.put(schemaName(c), c);
    }
    /** Journal v1 type identifiers are wire schema names, independent of Java package placement. */
    private static String schemaName(Class<?> type) {
        String name = type.getName();
        return name.startsWith("org.hft.engine.") ? "org.hft.simulation." + name.substring("org.hft.engine.".length()) : name;
    }
    static final class Writer implements AutoCloseable {
        private final DataOutputStream out;
        Writer(Path path) throws IOException {
            if (path.toAbsolutePath().getParent() != null) Files.createDirectories(path.toAbsolutePath().getParent());
            // Never overwrite the only record of unresolved orders.
            out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(path, StandardOpenOption.CREATE_NEW)));
            out.writeInt(MAGIC); out.writeInt(VERSION);
        }
        void append(Entry entry) throws IOException { frame(entry); }
        void finish(long count, String checksum) throws IOException {
            frame(List.of("CLEAN", count, checksum)); out.flush();
        }
        private void frame(Object value) throws IOException {
            var bytes = new ByteArrayOutputStream();
            try (var data = new DataOutputStream(bytes)) { encode(data, value); }
            var payload = bytes.toByteArray();
            if (payload.length > MAX_FRAME) throw new IOException("journal frame exceeds bound");
            var crc = new CRC32(); crc.update(payload);
            out.writeInt(payload.length); out.write(payload); out.writeInt((int) crc.getValue());
        }
        public void close() throws IOException { out.close(); }
    }
    static History read(Path path) throws IOException {
        var entries = new ArrayList<Entry>();
        try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
            if (in.readInt() != MAGIC || in.readInt() != VERSION) throw new IOException("journal format");
            while (true) {
                int length;
                try { length = in.readInt(); } catch (EOFException incomplete) { return new History(entries, false, ""); }
                if (length < 1 || length > MAX_FRAME) throw new IOException("journal frame length");
                byte[] bytes = in.readNBytes(length);
                int expected;
                try { expected = in.readInt(); } catch (EOFException incomplete) { return new History(entries, false, ""); }
                if (bytes.length != length) return new History(entries, false, "");
                var crc = new CRC32(); crc.update(bytes);
                if ((int) crc.getValue() != expected) throw new IOException("journal CRC mismatch");
                Object value;
                try (var data = new DataInputStream(new ByteArrayInputStream(bytes))) {
                    value = decode(data, 0);
                    if (data.available() != 0) throw new IOException("journal trailing frame bytes");
                }
                if (value instanceof Entry e) {
                    if (e.sequence() != entries.size() + 1L) throw new IOException("journal sequence gap");
                    entries.add(e);
                } else if (value instanceof List<?> footer && footer.size() == 3 && footer.get(0).equals("CLEAN")) {
                    if (!footer.get(1).equals((long) entries.size()) || in.read() != -1) throw new IOException("journal footer");
                    return new History(entries, true, (String) footer.get(2));
                } else throw new IOException("journal frame type");
            }
        }
    }
    private static void encode(DataOutputStream out, Object value) throws IOException {
        if (value instanceof String s) { out.writeByte(1); out.writeUTF(s); }
        else if (value instanceof Long l) { out.writeByte(2); out.writeLong(l); }
        else if (value instanceof Integer i) { out.writeByte(3); out.writeInt(i); }
        else if (value instanceof Boolean b) { out.writeByte(4); out.writeBoolean(b); }
        else if (value instanceof Byte b) { out.writeByte(5); out.writeByte(b); }
        else if (value instanceof BigDecimal d) { out.writeByte(6); out.writeUTF(d.toPlainString()); }
        else if (value instanceof Enum<?> e) { out.writeByte(7); out.writeUTF(schemaName(e.getDeclaringClass())); out.writeUTF(e.name()); }
        else if (value instanceof List<?> list) {
            out.writeByte(8); out.writeInt(list.size());
            for (var item : list) encode(out, item);
        } else if (value != null && TYPES.containsKey(schemaName(value.getClass())) && value.getClass().isRecord()) {
            out.writeByte(9); out.writeUTF(schemaName(value.getClass()));
            try {
                for (var c : value.getClass().getRecordComponents()) {
                    var accessor = c.getAccessor(); accessor.setAccessible(true); encode(out, accessor.invoke(value));
                }
            } catch (ReflectiveOperationException e) { throw new IOException(e); }
        } else throw new IOException("unsupported journal value");
    }
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object decode(DataInputStream in, int depth) throws IOException {
        if (depth > 32) throw new IOException("journal nesting");
        try {
            return switch (in.readUnsignedByte()) {
                case 1 -> in.readUTF();
                case 2 -> in.readLong();
                case 3 -> in.readInt();
                case 4 -> in.readBoolean();
                case 5 -> in.readByte();
                case 6 -> new BigDecimal(in.readUTF());
                case 7 -> {
                    var type = TYPES.get(in.readUTF());
                    if (type == null || !type.isEnum()) throw new IOException("journal enum");
                    yield Enum.valueOf((Class) type, in.readUTF());
                }
                case 8 -> {
                    int size = in.readInt();
                    if (size < 0 || size > MAX_FRAME || size > in.available()) throw new IOException("journal collection bound");
                    var list = new ArrayList<>(size);
                    for (int i = 0; i < size; i++) list.add(decode(in, depth + 1));
                    yield List.copyOf(list);
                }
                case 9 -> {
                    var type = TYPES.get(in.readUTF());
                    if (type == null || !type.isRecord()) throw new IOException("journal record");
                    RecordComponent[] components = type.getRecordComponents();
                    var values = new Object[components.length];
                    for (int i = 0; i < values.length; i++) values[i] = decode(in, depth + 1);
                    var constructor = type.getDeclaredConstructor(Arrays.stream(components).map(RecordComponent::getType).toArray(Class<?>[]::new));
                    constructor.setAccessible(true);
                    yield constructor.newInstance(values);
                }
                default -> throw new IOException("journal tag");
            };
        } catch (ReflectiveOperationException | RuntimeException invalid) { throw new IOException("invalid journal payload", invalid); }
    }
    static EngineState replay(History history) {
        return replay(history, wire -> { throw new IllegalStateException("offline replay cannot dispatch"); });
    }
    static EngineState replay(History history, java.util.function.Function<EngineWire, OrderGateway.Outcome> liveTransport) {
        var expected = new ArrayDeque<EngineState.Dispatch>();
        boolean[] replaying = {true};
        var state = new EngineState(wire -> {
            if (!replaying[0]) return liveTransport.apply(wire);
            if (expected.isEmpty()) throw new AssertionError("unrecorded replay outbound");
            var dispatch = expected.removeFirst();
            if (!dispatch.wire().equals(wire)) throw new AssertionError("replay outbound mismatch");
            return dispatch.outcome();
        });
        for (var e : history.entries()) {
            expected.addAll(e.dispatches());
            boolean failed = false;
            try { state.apply(e.sequence(), e.nanos(), e.event()); }
            catch (RuntimeException error) { failed = true; }
            if (failed != e.failed() || !expected.isEmpty()) throw new IllegalStateException("replay divergence at " + e.sequence());
        }
        if (history.clean() && !state.result().checksum().equals(history.checksum())) throw new IllegalStateException("replay final checksum mismatch");
        replaying[0] = false;
        return state;
    }
}
