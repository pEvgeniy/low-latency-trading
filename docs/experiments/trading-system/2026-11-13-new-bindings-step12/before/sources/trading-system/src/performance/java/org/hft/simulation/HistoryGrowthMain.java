package org.hft.simulation;

import org.hft.gateway.*;
import org.hft.marketdata.itch.ItchSessionReceiver;
import org.hft.orders.*;
import org.hft.risk.*;
import jdk.jfr.*;
import java.math.BigDecimal;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;

/** Fixed-prehistory one-command experiment. All setup, reflection, checkpoints and output are untimed. */
public final class HistoryGrowthMain {
    static final int[] HISTORIES = {0, 256, 512, 1024, 2048, 4096, 8192};
    private static final long FIRST = new SplittableRandom(2402).nextInt(2);
    private static final PreTradeRiskManager.MarketData MARKET = new PreTradeRiskManager.MarketData(99_900_000, 100_100_000, 0, true);
    @Name("org.hft.HistoryCycle") @Label("History measured slice") @StackTrace(false)
    static final class Slice extends Event { public int history, repeat, operations; public String kind; }

    static final class Fixture {
        final BenchmarkExchange exchange = new BenchmarkExchange(SimulationConfiguration.Policy.FIFO);
        final ArrayDeque<BenchmarkExchange.Response> responses = new ArrayDeque<>();
        final SimulatedTradingClient client;
        long nextId = 1;
        Fixture(int history) {
            client = new SimulatedTradingClient(token -> {
                token.verifyDispatch();
                responses.addLast(exchange.process(new BenchmarkExchange.Request(++nextId, System.nanoTime(), 0, token.command()), true));
                return OrderGateway.Outcome.SENT;
            }, () -> 0, 4096, 1_000_000, 1_000_000);
            apply(exchange.process(new BenchmarkExchange.Request(1, System.nanoTime(), -1, null), true));
            for (int i = 0; i < history; i++) cycle(command(i));
        }
        void apply(BenchmarkExchange.Response response) {
            for (var p : response.publications()) {
                for (var packet : p.market()) client.market(packet, ItchSessionReceiver.Feed.A);
                for (var own : p.own()) client.own(own.sequence(), own.update());
            }
        }
        void cycle(GatewayCommand command) {
            client.risk.marketData("TEST", MARKET);
            client.gateway.availableTokens();
            var decision = client.gateway.submit(command);
            if (decision.disposition() != GatewayDecision.Disposition.SENT) throw new IllegalStateException("not sent: " + decision);
            while (!responses.isEmpty()) apply(responses.removeFirst());
            if (client.gateway.queuedCommandCount() != 0) throw new IllegalStateException("unexpected queue");
        }
        byte[] check() throws Exception {
            var authority = exchange.authority();
            SimulationInvariantChecker.check(authority.book(), authority.orders(), authority.executions(), client);
            return BenchmarkWire.authority(authority);
        }
        Map<String, Integer> sizes() throws Exception {
            var result = new LinkedHashMap<String, Integer>();
            Object tracker = field(client.risk, "tracker"), journal = field(tracker, "journal");
            Object state = field(exchange.exchange.engine, "state"), ledger = field(client.quotes, "ledger");
            result.put("own_orders", size(tracker, "orders")); result.put("request_roots", size(tracker, "requestRoots"));
            result.put("native_reports", size(tracker, "nativeReports")); result.put("journal_entries", (Integer) field(journal, "size"));
            result.put("bindings", size(client.risk, "accountsByRoot")); result.put("reservations", size(client.risk, "reservations"));
            result.put("gateway_decisions", size(client.gateway, "decisions"));
            result.put("matching_used_ids", size(state, "usedIds")); result.put("matching_requests", size(state, "requests"));
            result.put("active_orders", size(state, "index"));
            result.put("ledger_fills", size(ledger, "fills")); result.put("awaiting_markout", size(ledger, "awaitingMarkout"));
            result.put("received_reports", size(client, "received")); result.put("pending_reports", size(client, "pending"));
            return result;
        }
    }
    static GatewayCommand command(int index) {
        boolean buy = ((index + FIRST) & 1) == 0;
        return new GatewayCommand("A", new OrderCommand.New("OE" + index, "TEST", buy ? OwnOrder.Side.BUY : OwnOrder.Side.SELL,
                1, BigDecimal.valueOf(buy ? 10010 : 9990)), Long.MAX_VALUE);
    }
    private static Object field(Object owner, String name) throws Exception {
        var field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner);
    }
    private static int size(Object owner, String name) throws Exception {
        var value = field(owner, name); return value instanceof Map<?, ?> m ? m.size() : ((Collection<?>) value).size();
    }
    static void assertSizes(Map<String, Integer> sizes, int history) {
        for (String key : List.of("own_orders", "request_roots", "bindings", "reservations", "gateway_decisions", "ledger_fills", "awaiting_markout"))
            if (sizes.get(key) != history) throw new IllegalStateException(key + " " + sizes);
        if (sizes.get("native_reports") != 2 * history || sizes.get("received_reports") != 2 * history
                || sizes.get("journal_entries") != 3 * history || sizes.get("pending_reports") != 0
                || sizes.get("matching_used_ids") != history + 2 || sizes.get("matching_requests") != history + 2
                || sizes.get("active_orders") != 2) throw new IllegalStateException("wrong prepared state: " + sizes);
    }

    private record Measurement(long nanos, long cpu, long bytes, long gcCount, long gcMillis, String stages) { }
    private static Measurement measure(int history, int repeat, String kind, int operations, Runnable action) {
        var event = new Slice(); event.history = history; event.repeat = repeat; event.kind = kind; event.operations = operations;
        long[] gc = ProcessCounters.gc();
        HistoryProbe.start(); event.begin();
        long bytes = HistoryProbe.allocated(), cpu = HistoryProbe.cpu(), start = System.nanoTime();
        action.run();
        long elapsed = System.nanoTime() - start, cpuDelta = HistoryProbe.cpu() - cpu, allocated = HistoryProbe.allocated() - bytes;
        event.end(); String stages = HistoryProbe.stop(history + "," + repeat + "," + kind); event.commit();
        long[] after = ProcessCounters.gc();
        return new Measurement(elapsed, cpuDelta, allocated, after[0] - gc[0], after[1] - gc[1], stages);
    }
    public static void main(String[] args) throws Exception {
        Path output = Path.of(args[0]); int fork = Integer.parseInt(args[1]), repeats = Integer.parseInt(args[2]);
        boolean recording = Boolean.parseBoolean(args[3]);
        if (repeats < 1 || repeats > 5) throw new IllegalArgumentException("bounded repeats1..5");
        Files.createDirectories(output);
        try (Recording jfr = new Recording()) {
            if (recording) {
                jfr.enable(Slice.class); jfr.enable("jdk.GCPhasePause").withThreshold(Duration.ZERO);
                jfr.enable("jdk.GarbageCollection"); jfr.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(10));
                jfr.start();
            }
            // Warm the same paths in disposable states; no history is added to a measured fixture.
            for (int i = 0; i < 5; i++) {
                var warm = new Fixture(2048); var command = command(2048);
                measure(2048, -1, "warmup", 1, () -> warm.cycle(command)); warm.check();
            }
            var summary = new StringBuilder("history,repeat,kind,operations,elapsed_nanos,cpu_nanos,allocated_bytes,gc_count,gc_millis\n");
            var stages = new StringBuilder("history,repeat,kind,group,method,calls,inclusive_nanos,exclusive_nanos,inclusive_bytes,exclusive_bytes\n");
            var sizes = new StringBuilder("history,repeat,boundary,collection,size\n");
            for (int repeat = 0; repeat < repeats; repeat++) {
                var order = new ArrayList<Integer>(); for (int history : HISTORIES) order.add(history);
                Collections.shuffle(order, new Random(2402L + fork * 100 + repeat));
                for (int history : order) {
                    var fixture = new Fixture(history); var command = command(history);
                    var before = fixture.sizes(); assertSizes(before, history);
                    var result = measure(history, repeat, "cycle", 1, () -> fixture.cycle(command));
                    append(summary, stages, history, repeat, "cycle", 1, result);
                    var after = fixture.sizes(); assertSizes(after, history + 1);
                    for (var entry : before.entrySet()) sizes.append(history).append(',').append(repeat).append(",before,")
                            .append(entry.getKey()).append(',').append(entry.getValue()).append('\n');
                    for (var entry : after.entrySet()) sizes.append(history).append(',').append(repeat).append(",after,")
                            .append(entry.getKey()).append(',').append(entry.getValue()).append('\n');
                    byte[] authority = fixture.check();
                    String name = "h" + history + "-r" + repeat;
                    Files.write(output.resolve(name + ".bin"), authority);
                    Files.writeString(output.resolve(name + ".sha256"), HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(authority)));
                    for (String control : List.of("scalar", "gateway_status", "risk_snapshot")) {
                        Runnable query = switch (control) {
                            case "scalar" -> () -> { for (int i = 0; i < 32; i++) { fixture.client.gateway.queuedCommandCount(); fixture.client.gateway.availableTokens(); } };
                            case "gateway_status" -> () -> { for (int i = 0; i < 32; i++) HistoryProbe.sink = fixture.client.gateway.status(); };
                            default -> () -> { for (int i = 0; i < 32; i++) HistoryProbe.sink = fixture.client.risk.snapshot(); };
                        };
                        append(summary, stages, history + 1, repeat, control, 32, measure(history + 1, repeat, control, 32, query));
                        if (!after.equals(fixture.sizes())) throw new IllegalStateException("readonly control mutated history");
                    }
                    Files.writeString(output.resolve("summary.csv"), summary); Files.writeString(output.resolve("stages.csv"), stages);
                    Files.writeString(output.resolve("sizes.csv"), sizes);
                    System.out.println(name + " PASS ns=" + result.nanos + " bytes=" + result.bytes);
                }
            }
            if (recording) {
                var fixture = new Fixture(8192);
                for (int i = 0; i < 512; i++) {
                    int history = 8192 + i; var command = command(history);
                    append(summary, stages, history, 0, "gc_growth", 1, measure(history, 0, "gc_growth", 1, () -> fixture.cycle(command)));
                }
                assertSizes(fixture.sizes(), 8704);
                Files.write(output.resolve("gc-growth-authority.bin"), fixture.check());
                Files.writeString(output.resolve("summary.csv"), summary); Files.writeString(output.resolve("stages.csv"), stages);
                jfr.stop(); jfr.dump(output.resolve("profile.jfr"));
            }
        }
    }
    private static void append(StringBuilder summary, StringBuilder stages, int history, int repeat, String kind, int operations, Measurement result) {
        summary.append(history).append(',').append(repeat).append(',').append(kind).append(',').append(operations).append(',')
                .append(result.nanos).append(',').append(result.cpu).append(',').append(result.bytes).append(',')
                .append(result.gcCount).append(',').append(result.gcMillis).append('\n');
        stages.append(result.stages);
    }
}
