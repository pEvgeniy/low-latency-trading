package org.hft.engine;

import org.hft.concurrent.RuntimeMpsc;
import org.hft.concurrent.RuntimeSpsc;
import org.hft.simulation.SimulationRuntimeAdapter;

import org.hft.matching.FifoAllocationPolicy;
import org.hft.matching.MatchingCommand;
import org.hft.risk.OrderGateway;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.LockSupport;

/** Three long-lived owners: trading state, simulated exchange/I/O, journal disk I/O.
 * API callers only publish immutable events. No public domain component references. */
public final class TradingEngine implements AutoCloseable {
    public record View(EngineLifecycle lifecycle, long sequence, boolean marketReady, boolean recovered,
                       long ownerThread, long outboundAccepted, long exchangeCompleted, long marketApplied, long ownApplied) { }
    public record Report(EngineLifecycle lifecycle, String checksum, long events, long position, long cash,
                         long fills, long outstandingNotional, int executionJournalEntries,
                         List<String> unresolved, long marketOverflows, long executionOverflows, String failure) {
        public Report { unresolved = List.copyOf(unresolved); }
    }
    private record Submission(EngineEvent event, CompletableFuture<Long> completion) { }
    private final EngineConfiguration config;
    private final EngineJournal.History prior;
    private final RuntimeSpsc<EngineEvent.Market> feed;
    private final RuntimeSpsc<EngineEvent> executions;
    private final RuntimeSpsc<EngineWire> outbound;
    private final RuntimeMpsc<Submission> controls;
    private final RuntimeSpsc<EngineJournal.Entry> journal;
    private final AtomicBoolean stopRequested = new AtomicBoolean(), killRequested = new AtomicBoolean();
    private final AtomicBoolean gapNext = new AtomicBoolean();
    private final AtomicInteger losses = new AtomicInteger();
    private final AtomicLong marketOverflows = new AtomicLong(), executionOverflows = new AtomicLong();
    private final CompletableFuture<Void> writerReady = new CompletableFuture<>();
    private final CompletableFuture<Report> completion = new CompletableFuture<>();
    private final Thread ownerThread, exchangeThread, writerThread;
    private volatile boolean accepting = true, workersStop, journalClosing, journalTrusted = true;
    private volatile Throwable workerFailure, writerFailure;
    private volatile EngineState.Result finalState;
    private volatile EngineAudit.Authority exchangeAudit;
    private volatile long exchangeCompleted, written;
    private long accepted, marketApplied, ownApplied;
    private volatile View view = new View(EngineLifecycle.STARTING, 0, false, false, -1, 0, 0, 0, 0);

    public TradingEngine(EngineConfiguration config) throws IOException {
        this(config, null);
    }
    /** Simulator restart only. A fresh journal includes its verified prefix; source is never overwritten.
     * Unclean journals cannot establish complete dispatch authority and are diagnostic-only. */
    public TradingEngine(EngineConfiguration config, Path resume) throws IOException {
        this.config = config;
        prior = resume == null ? null : EngineJournal.read(resume);
        if (prior != null && !prior.clean()) throw new IOException("unclean journal: offline inspection and external authority required; live resume refused");
        feed = new RuntimeSpsc<>(config.queueCapacity()); executions = new RuntimeSpsc<>(config.queueCapacity());
        outbound = new RuntimeSpsc<>(config.queueCapacity()); controls = new RuntimeMpsc<>(config.queueCapacity());
        journal = new RuntimeSpsc<>(config.journalCapacity());
        writerThread = new Thread(this::writeJournal, "trading-journal");
        exchangeThread = new Thread(this::exchangeLoop, "exchange-io");
        ownerThread = new Thread(this::ownerLoop, "trading-engine-owner");
        // A broken adapter or filesystem must not keep the JVM alive beyond bounded close().
        writerThread.setDaemon(true); exchangeThread.setDaemon(true); ownerThread.setDaemon(true);
        writerThread.start();
        try { writerReady.get(5, TimeUnit.SECONDS); }
        catch (Exception e) { workersStop = true; journalClosing = true; throw new IOException("journal startup failed", e); }
        exchangeThread.start(); ownerThread.start();
    }
    public View view() { return view; }
    public CompletableFuture<Long> evaluate() { return submit(new EngineEvent.Control(EngineEvent.Action.EVALUATE)); }
    public CompletableFuture<Long> recover() { return submit(new EngineEvent.Control(EngineEvent.Action.RECOVER)); }
    public CompletableFuture<Long> authorize(String operator, boolean authorized) {
        if (operator == null || operator.isBlank()) throw new IllegalArgumentException("operator");
        return submit(new EngineEvent.Control(EngineEvent.Action.AUTHORIZE, operator, authorized));
    }
    public CompletableFuture<Long> external(MatchingCommand command) { return submit(new EngineEvent.External(command)); }
    /** Emergency latches do not depend on admission to an already full control queue. */
    public void kill() { killRequested.set(true); }
    public void requestStop() { accepting = false; stopRequested.set(true); }
    /** Fault injection is transport-owned; never touches client trading state. */
    public void dropNextMarketPacket() { gapNext.set(true); }
    private CompletableFuture<Long> submit(EngineEvent event) {
        var future = new CompletableFuture<Long>();
        if (!accepting || !controls.offer(new Submission(event, future)))
            future.completeExceptionally(new RejectedExecutionException("control not admitted; retry explicitly"));
        else if (!accepting)
            future.completeExceptionally(new RejectedExecutionException("shutdown raced admission; inspect journal for outcome"));
        return future;
    }
    public Report await(Duration timeout) throws Exception { return completion.get(timeout.toMillis(), TimeUnit.MILLISECONDS); }
    public void close() throws Exception {
        requestStop();
        Report report = await(Duration.ofMillis(config.shutdownMillis() + 6000));
        if (report.lifecycle() == EngineLifecycle.FAILED) throw new IllegalStateException(report.failure());
        if (!report.unresolved().isEmpty()) throw new IllegalStateException("shutdown retains unresolved obligations: " + report.unresolved());
    }
    private void idle() { LockSupport.parkNanos(config.idleNanos()); }
    private void writeJournal() {
        try (var writer = new EngineJournal.Writer(config.journal())) {
            if (prior != null) for (var entry : prior.entries()) { writer.append(entry); written = entry.sequence(); }
            writerReady.complete(null);
            while (true) {
                var entry = journal.poll();
                if (entry != null) { writer.append(entry); written = entry.sequence(); }
                else if (journalClosing) {
                    if (journalTrusted && finalState != null && written == finalState.sequence())
                        writer.finish(written, finalState.checksum());
                    break;
                } else idle();
            }
        } catch (Throwable failure) { writerFailure = failure; writerReady.completeExceptionally(failure); }
    }
    private void exchangeLoop() {
        SimulationRuntimeAdapter.Exchange exchange = null;
        try {
            boolean[] restoring = {prior != null};
            exchange = new SimulationRuntimeAdapter.Exchange(new FifoAllocationPolicy(), publication -> {
                if (restoring[0]) return;
                for (var packet : publication.market()) {
                    if (gapNext.compareAndSet(true, false)) continue;
                    if (!feed.offer(new EngineEvent.Market(packet))) {
                        marketOverflows.incrementAndGet(); losses.getAndUpdate(v -> v | 1);
                    }
                }
                for (var own : publication.own()) critical(new EngineEvent.Own(own.sequence(), own.update()));
            });
            if (prior != null) {
                for (var entry : prior.entries()) for (var dispatch : entry.dispatches()) {
                    if (dispatch.outcome() == OrderGateway.Outcome.DEFINITELY_NOT_SENT) continue;
                    switch (dispatch.wire()) {
                        case EngineWire.Command c -> exchange.receive(c.command());
                        case EngineWire.External x -> exchange.external(x.command());
                        case EngineWire.Recover ignored -> { }
                    }
                }
            }
            restoring[0] = false;
            while (!workersStop) {
                var wire = outbound.poll();
                if (wire == null) { idle(); continue; }
                switch (wire) {
                    case EngineWire.Command c -> exchange.receive(c.command());
                    case EngineWire.External x -> exchange.external(x.command());
                    case EngineWire.Recover recovery -> {
                        // Detached authority built by exchange owner; applied only in suspended recovery.
                        var packets = exchange.replay(1, Math.toIntExact(exchange.heartbeat().sequence() - 1));
                        critical(new EngineEvent.Recovery(recovery.requestId(), packets, exchange.ownArchive(), exchange.authority(), exchange.nextOwnSequence()));
                    }
                }
                exchangeCompleted++;
            }
        } catch (Throwable failure) { if (!workersStop) workerFailure = failure; }
        finally {
            if (exchange != null) {
                try {
                    exchange.assertInvariants();
                    exchangeAudit = new EngineAudit.Authority(exchange.book(), exchange.ownOrders(), exchange.executions());
                } catch (Throwable failure) { workerFailure = failure; }
            }
        }
    }
    private void critical(EngineEvent event) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(config.shutdownMillis());
        boolean flagged = false;
        while (!executions.offer(event)) {
            if (!flagged) {
                flagged = true; executionOverflows.incrementAndGet(); losses.getAndUpdate(v -> v | 2);
            }
            if (workersStop) return;
            if (System.nanoTime() >= deadline) throw new IllegalStateException("execution ingress deadline; authority retained at exchange");
            idle(); // I/O producer backpressure, never trading owner.
        }
    }
    private void ownerLoop() {
        java.util.function.Function<EngineWire, OrderGateway.Outcome> transport = wire -> {
            if (outbound.offer(wire)) { accepted++; return OrderGateway.Outcome.SENT; }
            return OrderGateway.Outcome.DEFINITELY_NOT_SENT;
        };
        EngineState state;
        try { state = prior == null ? new EngineState(transport) : EngineJournal.replay(prior, transport); }
        catch (Throwable invalid) {
            accepting = false; workersStop = true; journalTrusted = false; journalClosing = true;
            completion.completeExceptionally(invalid); return;
        }
        long base = prior == null || prior.entries().isEmpty() ? 0 : prior.entries().getLast().nanos();
        long origin = System.nanoTime() - base, stopDeadline = Long.MAX_VALUE, nextTick = System.nanoTime();
        String failure = "";
        try {
            process(state, origin, new EngineEvent.Control(prior == null ? EngineEvent.Action.START : EngineEvent.Action.RESTART));
            while (state.lifecycle() != EngineLifecycle.STOPPED && state.lifecycle() != EngineLifecycle.FAILED) {
                if (writerFailure != null || workerFailure != null) throw new IllegalStateException("runtime worker failure", writerFailure != null ? writerFailure : workerFailure);
                if (stopRequested.getAndSet(false) && state.lifecycle() != EngineLifecycle.STOPPING) {
                    stopDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(config.shutdownMillis());
                    process(state, origin, new EngineEvent.Control(EngineEvent.Action.STOP));
                }
                if (killRequested.getAndSet(false)) process(state, origin, new EngineEvent.Control(EngineEvent.Action.KILL));
                int loss = losses.getAndSet(0);
                if ((loss & 1) != 0) process(state, origin, new EngineEvent.Control(EngineEvent.Action.GAP));
                if ((loss & 2) != 0) process(state, origin, new EngineEvent.Control(EngineEvent.Action.EXECUTION_LOSS));
                int n = 0;
                for (int i = 0; i < config.batchSize(); i++) {
                    var e = executions.poll(); if (e == null) break;
                    process(state, origin, e); n++;
                }
                for (int i = 0; i < config.batchSize(); i++) {
                    var e = feed.poll(); if (e == null) break;
                    process(state, origin, e); n++;
                }
                for (int i = 0; i < config.batchSize(); i++) {
                    var s = controls.poll(); if (s == null) break;
                    if (state.lifecycle() == EngineLifecycle.STOPPING) s.completion().completeExceptionally(new RejectedExecutionException("stopping"));
                    else {
                        try { process(state, origin, s.event()); s.completion().complete(state.sequence()); }
                        catch (Throwable error) { s.completion().completeExceptionally(error); throw error; }
                    }
                    n++;
                }
                if (state.lifecycle() == EngineLifecycle.STOPPING) {
                    if (System.nanoTime() >= stopDeadline || (state.settled() && accepted == exchangeCompleted && feed.size() == 0 && executions.size() == 0))
                        process(state, origin, new EngineEvent.Control(EngineEvent.Action.FINISH));
                    else if (System.nanoTime() >= nextTick) {
                        process(state, origin, new EngineEvent.Control(EngineEvent.Action.TICK));
                        nextTick = System.nanoTime() + 1_000_000;
                    }
                }
                publishView(state);
                if (n == 0) idle();
            }
        } catch (Throwable error) {
            failure = error.toString(); journalTrusted = false;
            try { state.apply(state.sequence() + 1, Math.max(0, System.nanoTime() - origin), new EngineEvent.Control(EngineEvent.Action.FAILURE)); }
            catch (Throwable secondary) { failure += "; fail-closed transition: " + secondary; }
        } finally {
            accepting = false; workersStop = true;
            Submission pending;
            while ((pending = controls.poll()) != null) pending.completion().completeExceptionally(new RejectedExecutionException("engine stopped"));
            // Lifecycle is bounded even when an external adapter/filesystem is stuck.
            try { exchangeThread.join(1000); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); failure += "; interrupted joining workers"; }
            if (workerFailure != null) { failure += "; exchange: " + workerFailure; journalTrusted = false; }
            finalState = state.result();
            try {
                if (failure.isEmpty() && exchangeAudit != null && finalState.unresolved().isEmpty() && accepted == exchangeCompleted)
                    EngineAudit.check(exchangeAudit, finalState);
            } catch (Throwable invalid) { failure += "; shutdown audit: " + invalid; journalTrusted = false; }
            publishView(state); journalClosing = true;
            try { writerThread.join(2000); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); failure += "; interrupted joining journal"; }
            if (exchangeThread.isAlive() || writerThread.isAlive()) failure += "; worker join deadline exceeded";
            if (writerFailure != null) failure += "; journal: " + writerFailure;
            EngineLifecycle finalLifecycle = failure.isEmpty() ? finalState.lifecycle() : EngineLifecycle.FAILED;
            if (finalLifecycle != view.lifecycle()) view = new View(finalLifecycle, view.sequence(), view.marketReady(), false,
                    view.ownerThread(), view.outboundAccepted(), view.exchangeCompleted(), view.marketApplied(), view.ownApplied());
            completion.complete(new Report(finalLifecycle, finalState.checksum(), finalState.sequence(), finalState.accounting().position(),
                    finalState.accounting().cash(), finalState.accounting().fillCount(), finalState.risk().global().outstandingNotional(), finalState.journal().size(),
                    finalState.unresolved(), marketOverflows.get(), executionOverflows.get(), failure));
        }
    }
    private void publishView(EngineState state) {
        view = new View(state.lifecycle(), state.sequence(), state.marketReady(), state.recovered(), Thread.currentThread().threadId(),
                accepted, exchangeCompleted, marketApplied, ownApplied);
    }
    private void process(EngineState state, long origin, EngineEvent event) {
        if (!journal.hasSpace()) throw new IllegalStateException("journal ingress full; unrecorded mutation forbidden");
        long nanos = Math.max(0, System.nanoTime() - origin);
        List<EngineState.Dispatch> dispatches;
        boolean failed = false;
        try { dispatches = state.apply(state.sequence() + 1, nanos, event); }
        catch (RuntimeException error) {
            failed = true; dispatches = state.dispatches();
            if (!journal.offer(new EngineJournal.Entry(state.sequence(), nanos, event, dispatches, true))) throw new AssertionError("journal capacity reservation");
            throw error;
        }
        if (!journal.offer(new EngineJournal.Entry(state.sequence(), nanos, event, dispatches, failed))) throw new AssertionError("journal capacity reservation");
        if (event instanceof EngineEvent.Market) marketApplied++;
        if (event instanceof EngineEvent.Own) ownApplied++;
    }
}
