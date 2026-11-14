package org.hft.simulation;

import org.hft.gateway.*;
import org.hft.marketdata.itch.ItchSessionReceiver;
import org.hft.orderbook.*;
import org.hft.orders.*;
import org.hft.risk.*;
import org.hft.strategy.*;
import java.math.BigDecimal;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/** Finite trace open-loop scheduler separate from LLT-024.1 scheduler. Exactly one trading owner.
 * Polling never occurs inside risk's send callback. Bounded transport overflow is definitely-not-sent.
 * The trace's due times are immutable even when the trading owner falls behind.
 */
final class BenchmarkRunner {
    record Pending(long sent, long scheduled, long received, boolean order, boolean source) { }
    private final BenchmarkConfiguration config;
    private final BenchmarkMode mode;
    final BenchmarkMetrics metrics;
    final SimulatedTradingClient client;
    private final Map<Long, Pending> pending = new HashMap<>();
    private final Map<String, long[]> commandCausality = new HashMap<>();
    private final long origin = System.nanoTime();
    private long nextId, scheduled, received;
    private long strategyFinished, lastDispatch;
    private final Runnable strategyProbe = () -> strategyFinished = System.nanoTime();
    private boolean measured;
    // A/B control for the original telemetry only. Business code always uses its existing API.
    private final boolean snapshotTelemetry = Boolean.getBoolean("llt.snapshotTelemetry");
    private long[] trace;
    private SyntheticItch.Packet[] marketTrace;
    private long sequence = 3;
    BenchmarkRunner(BenchmarkConfiguration c, BenchmarkMode mode) {
        config = c; this.mode = mode; metrics = new BenchmarkMetrics(false);
        client = new SimulatedTradingClient(this::send, () -> System.nanoTime() - origin, 4096,
                c.profile() == BenchmarkConfiguration.Profile.CAPACITY ? 1_000_000 : 5,
                c.profile() == BenchmarkConfiguration.Profile.CAPACITY ? 1_000_000 : 10);
        var random = new SplittableRandom(c.seed()); trace = new long[c.count() + c.warmup()];
        // Immutable alternating side trace; seed chooses initial side, not transport-dependent feedback.
        long first = random.nextInt(2);
        for (int i = 0; i < trace.length; i++) trace[i] = i + first;
    }
    private OrderGateway.Outcome send(RiskReservation token) {
        token.verifyDispatch();
        long id = ++nextId, start = System.nanoTime();
        lastDispatch = start;
        var causality = commandCausality.remove(token.requestId());
        long causeScheduled = causality == null ? scheduled : causality[0];
        long causeReceived = causality == null ? received : causality[1];
        var request = new BenchmarkExchange.Request(id, start, 0, token.command());
        if (!mode.offer(request)) return OrderGateway.Outcome.DEFINITELY_NOT_SENT;
        pending.put(id, new Pending(start, causeScheduled, causeReceived, true, false));
        if (measured && strategyFinished > 0) metrics.record("riskGateway", start - strategyFinished);
        if (measured) metrics.orders++;
        observeQueue();
        return OrderGateway.Outcome.SENT;
    }
    private void observeQueue() {
        if (measured) {
            metrics.maxOccupancy = Math.max(metrics.maxOccupancy, mode.occupancy());
            metrics.maxOutstanding = Math.max(metrics.maxOutstanding, pending.size());
            metrics.gatewayMaxQueue = Math.max(metrics.gatewayMaxQueue, queuedCommands());
        }
    }
    private void response(BenchmarkExchange.Response r) {
        if (r.id() == -5) return;
        var p = pending.remove(r.id());
        if (p == null) throw new IllegalStateException("duplicate/unknown response " + r.id());
        long arrived = System.nanoTime();
        // Market first, then all own reports in publication FIFO, matching LLT-024.1 ordering.
        for (var publication : r.publications()) {
            for (var packet : publication.market()) {
                long t1 = System.nanoTime();
                client.market(packet, ItchSessionReceiver.Feed.A);
                if (measured) { metrics.marketMessages++; metrics.record("book", System.nanoTime() - t1); }
            }
            for (var own : publication.own()) client.own(own.sequence(), own.update());
        }
        long end = System.nanoTime();
        if (measured) {
            metrics.record("matching", r.matchingNanos());
            if (r.queueWait() >= 0) metrics.record("requestQueue", r.queueWait());
            metrics.record("transportRoundTrip", Math.max(0, arrived - p.sent() - r.matchingNanos()));
            if (p.order()) {
                metrics.completed++;
                metrics.record("tradeRoundTrip", end - p.sent()); metrics.record("fullCycle", end - p.received());
                metrics.record("scheduledFullCycle", end - p.scheduled());
            }
        }
        // Each external response is a scheduled source MD batch; feedback commands use this causality.
        if (p.source()) {
            scheduled = p.scheduled(); received = arrived;
            if (measured) { metrics.consumed++; metrics.record("ingress", arrived - scheduled); }
            evaluate();
        }
    }
    private void evaluate() {
        long start = System.nanoTime(); lastDispatch = 0; strategyFinished = 0;
        if (measured && availableTokens() == 0) metrics.throttledDecisions++;
        client.evaluate(metrics.enabled ? strategyProbe : null);
        if (measured) {
            if (strategyFinished > 0) metrics.record("l2AndStrategy", strategyFinished - start);
            metrics.record("decision", (lastDispatch == 0 ? System.nanoTime() : lastDispatch) - received);
        }
        strategyFinished = 0;
    }
    private int queuedCommands() {
        return snapshotTelemetry ? client.gateway.status().queued() : client.gateway.queuedCommandCount();
    }
    private long availableTokens() {
        return snapshotTelemetry ? client.gateway.status().availableTokens() : client.gateway.availableTokens();
    }
    private void drain() {
        long deadline = System.nanoTime() + 60_000_000_000L;
        while (!pending.isEmpty() || queuedCommands() > 0) {
            mode.poll(this::response); client.gateway.drain(); observeQueue();
            if (System.nanoTime() > deadline) throw new IllegalStateException("drain timeout outstanding=" + pending.size() + " gateway=" + queuedCommands());
            Thread.onSpinWait();
        }
    }
    private void source(int index, long due) {
        received = System.nanoTime(); scheduled = due;
        if (config.workload() == BenchmarkConfiguration.Workload.W1) {
            long t1 = received;
            client.market(marketTrace[index], ItchSessionReceiver.Feed.A);
            long t2 = System.nanoTime();
            var l2 = new L2Projection(client.book()).snapshot();
            var m = new MarketSnapshot("TEST", l2.bestBid().orElseThrow(), l2.bestAsk().orElseThrow(), 0, 0, true);
            var decision = new InventoryAwareStrategy().evaluate(m, new InventorySnapshot(0,0,0,0,0), StrategyParameters.defaults());
            if (decision.bid().isEmpty()) throw new IllegalStateException("W1 no decision");
            if (measured) { metrics.consumed++; metrics.marketMessages++; metrics.record("ingress", t1 - due); metrics.record("book", t2 - t1);
                metrics.record("l2AndStrategy", System.nanoTime() - t2); metrics.record("decision", System.nanoTime() - t1); }
        } else if (config.workload() == BenchmarkConfiguration.Workload.W2) {
            lastDispatch = 0; strategyFinished = received;
            long now = System.nanoTime() - origin;
            client.risk.marketData("TEST", new PreTradeRiskManager.MarketData(9990L * PreTradeRiskManager.MONEY_SCALE, 10010L * PreTradeRiskManager.MONEY_SCALE, now, true));
            boolean buy = (trace[index] & 1) == 0;
            var command = new OrderCommand.New("OE" + index, "TEST", buy ? OwnOrder.Side.BUY : OwnOrder.Side.SELL, 1, BigDecimal.valueOf(buy ? 10010 : 9990));
            commandCausality.put(command.requestId(), new long[]{due, received});
            var result = client.gateway.submit(new GatewayCommand("A", command, now + 250_000_000L));
            strategyFinished = 0;
            if (result.disposition() == GatewayDecision.Disposition.REJECTED) commandCausality.remove(command.requestId());
            observeQueue();
            if (measured) {
                metrics.consumed++; if (result.disposition() == GatewayDecision.Disposition.REJECTED) metrics.rejected++;
                metrics.record("ingress", received - due); metrics.record("decision", (lastDispatch == 0 ? System.nanoTime() : lastDispatch) - received);
            }
        } else {
            long id = ++nextId;
            if (mode.offer(new BenchmarkExchange.Request(id, received, trace[index], null))) {
                pending.put(id, new Pending(received, due, received, false, true));
                if (measured) metrics.external++;
            } else if (measured) metrics.dropped++;
            observeQueue();
        }
    }
    BenchmarkMetrics run() throws Exception {
        // Seed before timed interval; identical authoritative/client book in every mode.
        long id = ++nextId, now = System.nanoTime();
        pending.put(id, new Pending(now, now, now, false, false));
        if (!mode.offer(new BenchmarkExchange.Request(id, now, -1, null))) throw new IllegalStateException("seed not admitted");
        drain();
        if (config.workload() == BenchmarkConfiguration.Workload.W1) {
            marketTrace = new SyntheticItch.Packet[trace.length];
            for (int i = 0; i < trace.length; i++) marketTrace[i] = SyntheticItch.packet("SIM0000001", sequence++,
                    SyntheticItch.encode(new BookEvent.CancelPartial(1 + (trace[i] & 1), 1), 7, i + 1));
        }
        for (int i = 0; i < config.warmup(); i++) { source(i, System.nanoTime()); mode.poll(this::response); }
        drain();
        // Same matching process is warmed, no server JVM restart at measurement boundary.
        var gate = new BenchmarkExchange.Request(-5, 0, -5, null);
        long gateDeadline = System.nanoTime() + 30_000_000_000L;
        while (!mode.offer(gate)) { if (System.nanoTime() > gateDeadline) throw new IllegalStateException("gate timeout"); Thread.onSpinWait(); }
        boolean[] gated = {false};
        while (!gated[0]) { mode.poll(r -> { if (r.id() != -5) throw new IllegalStateException("gate order"); gated[0] = true; });
            if (System.nanoTime() > gateDeadline) throw new IllegalStateException("gate response timeout"); }
        var windows = BenchmarkWindows.create(config);
        var phase = BenchmarkMeasurementEvent.create(config);
        long fullBefore = mode.fullAttempts(); long warmFills = client.quotes.snapshot().fillCount();
        long notSentBefore = client.risk.journal().stream().filter(e -> e instanceof ExecutionJournal.LocalNotSent).count();
        long quoteRejectsBefore = client.quotes.snapshot().riskRejects();
        long allocatedBefore = ProcessCounters.allocated(); long[] gcBefore = ProcessCounters.gc();
        measured = true; metrics.enabled = config.probes();
        if (phase != null) phase.start();
        long start = System.nanoTime();
        if (windows != null) windows.start(start, allocatedBefore, gcBefore);
        for (int i = 0; i < config.count(); i++) {
            long due = config.arrival(start, i);
            while (System.nanoTime() < due) { mode.poll(this::response); Thread.onSpinWait(); }
            mode.poll(this::response); source(config.warmup() + i, due);
            if (windows != null && i + 1 < config.count() && windows.boundary(i + 1))
                windows.capture(i + 1, System.nanoTime(), ProcessCounters.allocated(), ProcessCounters.gc());
        }
        long inputEnd = System.nanoTime(); drain(); long end = System.nanoTime();
        if (phase != null) phase.stop(end - start);
        metrics.elapsedNanos = end - start; metrics.drainNanos = end - inputEnd;
        metrics.allocatedBytes = ProcessCounters.allocated() - allocatedBefore;
        long[] gcAfter = ProcessCounters.gc(); metrics.gcCount = gcAfter[0] - gcBefore[0]; metrics.gcMillis = gcAfter[1] - gcBefore[1];
        if (windows != null) windows.capture(config.count(), end, allocatedBefore + metrics.allocatedBytes, gcAfter);
        if (phase != null) phase.commit();
        metrics.fills = client.quotes.snapshot().fillCount() - warmFills;
        metrics.notSent = client.risk.journal().stream().filter(e -> e instanceof ExecutionJournal.LocalNotSent).count() - notSentBefore;
        metrics.rejected += client.quotes.snapshot().riskRejects() - quoteRejectsBefore;
        metrics.gatewayQueued = queuedCommands();
        metrics.full = mode.fullAttempts() - fullBefore;
        if (metrics.orders != metrics.completed || !pending.isEmpty()) throw new IllegalStateException("unexplained command loss");
        var authority = mode.authority();
        if (config.mode() == BenchmarkConfiguration.Mode.AERON_IPC) metrics.maxOccupancy = -1;
        if (config.workload() == BenchmarkConfiguration.Workload.W1) {
            var expected = new OrderBook(); expected.apply(new BookEvent.Add(1, Side.BUY, 9990, 1_000_000)); expected.apply(new BookEvent.Add(2, Side.SELL, 10010, 1_000_000));
            for (long side : trace) expected.apply(new BookEvent.CancelPartial(1 + (side & 1), 1));
            SimulationInvariantChecker.same("W1 trace reconstruction", expected.snapshot(Integer.MAX_VALUE), client.book());
            authority = new BenchmarkExchange.Authority(client.book(), List.of(), List.of());
        } else SimulationInvariantChecker.check(authority.book(), authority.orders(), authority.executions(), client);
        if (mode instanceof SpscMode spsc) Files.writeString(config.output().resolve("exchange.metrics"), "allocatedBytes=" + spsc.allocatedBytes + "\nresponseFull=" + spsc.responseFull + "\n");
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(BenchmarkWire.authority(authority)));
        Files.write(config.output().resolve("verified-authority.bin"), BenchmarkWire.authority(authority));
        Files.writeString(config.output().resolve("final-state.txt"), "strategy=" + client.quotes.snapshot() + "\nrisk=" + client.risk.snapshot() + "\nbook=" + client.book() + "\n");
        metrics.write(config.output(), config, pending.size(), hash, warmFills);
        if (windows != null) windows.write(config.output());
        if (phase != null) phase.write(config.output());
        return metrics;
    }
}
