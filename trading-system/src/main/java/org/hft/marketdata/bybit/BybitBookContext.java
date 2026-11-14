package org.hft.marketdata.bybit;

import io.netty.channel.EventLoop;
import io.netty.util.concurrent.ScheduledFuture;
import org.hft.engine.NettyConfiguration;
import org.hft.marketdata.*;
import org.hft.orderbook.L2OrderBook;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** Full-depth L2 bootstrap: REST must match a buffered (seq,u) pair exactly. */
final class BybitBookContext {
    private final EventLoop owner;
    private final NettyConfiguration config;
    private final BybitDecoder decoder;
    private final BybitMarketDataAdapter.BootstrapSource source;
    private final LongSupplier clock;
    private final ArrayDeque<BybitDecoder.Delta> pending = new ArrayDeque<>();
    private InstrumentMetadata metadata;
    private L2OrderBook book, candidate;
    private String state = "BUFFERING", reason = "startup";
    private long generation, update, sequence, fresh = -1, bufferedBytes, snapshotU, snapshotSeq;
    private int attempts;
    private boolean connected, subscribed, replayScheduled, anchored, stopped;
    private ScheduledFuture<?> timer;

    BybitBookContext(EventLoop owner, InstrumentMetadata metadata, NettyConfiguration config,
                     BybitDecoder decoder, BybitMarketDataAdapter.BootstrapSource source, LongSupplier clock) {
        this.owner = owner; this.metadata = metadata; this.config = config; this.decoder = decoder; this.source = source; this.clock = clock;
        book = new L2OrderBook(config.maxLevels());
    }
    private void check() { if (!owner.inEventLoop()) throw new IllegalStateException("Bybit book outside owner"); }
    void connected() { check(); connected = true; subscribed = false; attempts = 0; invalidate("await subscription"); }
    void subscribed() {
        check(); if(subscribed)return; subscribed = true;
        if (!pending.isEmpty()) request();
        else timer=owner.schedule(()->{if(!stopped&&pending.isEmpty()&&state.equals("DESYNCHRONIZED")){state="FAILED";reason="no first delta before bootstrap deadline";}},config.requestTimeoutMillis(),TimeUnit.MILLISECONDS);
    }
    void disconnected() { check(); connected = false; subscribed = false; invalidate("disconnect"); }
    void stop() { check(); stopped = true; invalidate("STOPPED"); state = "STOPPED"; }
    private void invalidate(String why) {
        generation++; candidate = null; pending.clear(); bufferedBytes = 0; replayScheduled = false; anchored = false;
        if (timer != null) timer.cancel(false);
        state = "DESYNCHRONIZED"; reason = why;
    }
    private void recover(String why) {
        if (state.equals("SYNCED")) attempts = 0;
        invalidate(why);
        if (connected && subscribed && !stopped) state = "BUFFERING";
    }
    void invalid(String why) { check(); if (stopped || state.equals("FAILED")) return; recover(why); }
    void delta(BybitDecoder.Delta delta) {
        check(); if (stopped || !connected || state.equals("FAILED")) return;
        if (!delta.symbol().equals(metadata.symbol())) throw new IllegalArgumentException("Bybit symbol ownership");
        boolean synced = state.equals("SYNCED");
        if (delta.updateId() == 1 && !(synced && update == 1 && delta.sequence() == sequence)
                && !(pending.peekLast() != null && pending.peekLast().updateId() == 1 && pending.peekLast().sequence() == delta.sequence()))
            recover("u=1 restart; refresh metadata + snapshot");
        if (state.equals("SYNCED")) {
            if (delta.sequence() < sequence || delta.updateId() <= update) return;
            if (delta.updateId() != update + 1) recover("update ID gap");
            else {
                try { apply(book, delta); update = delta.updateId(); sequence = delta.sequence(); fresh = delta.receivedNanos(); }
                catch (RuntimeException bad) { recover("invalid delta: " + bad.getMessage()); }
                return;
            }
        }
        var previous = pending.peekLast();
        if (previous != null) {
            if (delta.sequence() < previous.sequence() || delta.updateId() < previous.updateId()) return;
            if (delta.updateId() == previous.updateId() && delta.sequence() == previous.sequence()) return;
            if (delta.updateId() != previous.updateId() + 1) recover("buffered update ID gap");
        }
        if (pending.size() >= config.maxBufferedUpdates() || bufferedBytes + delta.bytes() > config.maxBufferedBytes()) {
            invalidate("bounded Bybit bootstrap buffer overflow"); state = "FAILED"; return;
        }
        pending.addLast(delta); bufferedBytes += delta.bytes();
        if (subscribed && (state.equals("BUFFERING") || state.equals("DESYNCHRONIZED"))) request();
        if (candidate != null) replay();
    }
    private void request() {
        if (stopped || !connected || !subscribed || pending.isEmpty() || state.equals("FAILED")) return;
        if (++attempts > config.maxAttempts()) { state = "FAILED"; reason = "Bybit bootstrap retry exhaustion"; return; }
        if(timer!=null)timer.cancel(false);
        state = "SNAPSHOT_REQUESTED"; long epoch = ++generation;
        timer = owner.schedule(() -> failed(epoch, "metadata/snapshot/anchor timeout"), config.requestTimeoutMillis(), TimeUnit.MILLISECONDS);
        try {
            source.request(metadata.symbol(), epoch, reply -> {
                if (owner.inEventLoop()) snapshot(epoch, reply);
                else { var copy = new BybitMarketDataAdapter.Bootstrap(reply.metadata(), reply.snapshot().clone()); owner.execute(() -> snapshot(epoch, copy)); }
            }, bad -> { if (owner.inEventLoop()) failed(epoch, bad.toString()); else owner.execute(() -> failed(epoch, bad.toString())); });
        } catch (RuntimeException bad) { failed(epoch, bad.toString()); }
    }
    private void failed(long epoch, String why) {
        if (stopped || epoch != generation || state.equals("FAILED")) return;
        if (timer != null) timer.cancel(false);
        candidate = null; replayScheduled = false; state = "RECOVERING"; reason = why;
        generation++;
        timer = owner.schedule(() -> { state = "BUFFERING"; request(); }, config.retryMillis(), TimeUnit.MILLISECONDS);
    }
    private void snapshot(long epoch, BybitMarketDataAdapter.Bootstrap reply) {
        check(); if (stopped || epoch != generation || !connected || state.equals("FAILED")) return;
        try {
            if (!reply.metadata().symbol().equals(metadata.symbol())) throw new IllegalArgumentException("snapshot metadata symbol");
            var data = decoder.result(reply.snapshot());
            if (!BybitDecoder.text(data, "s").equals(metadata.symbol())) throw new IllegalArgumentException("snapshot symbol");
            snapshotU = BybitDecoder.number(data, "u"); snapshotSeq = BybitDecoder.number(data, "seq");
            if (snapshotU == 0) throw new IllegalArgumentException("snapshot update ID");
            if (!pending.isEmpty() && snapshotSeq < pending.getFirst().sequence()) { failed(epoch, "snapshot older than first delta"); return; }
            var prepared = new L2OrderBook(config.maxLevels());
            prepared.snapshot(decoder.levels(data, "b", reply.metadata(), config.maxLevels()), decoder.levels(data, "a", reply.metadata(), config.maxLevels()));
            metadata = reply.metadata(); candidate = prepared; anchored = false; state = "REPLAYING";
            replay(); // Keep original deadline until the exact (seq,u) anchor is seen.
        } catch (RuntimeException bad) { failed(epoch, "invalid Bybit snapshot: " + bad.getMessage()); }
    }
    private void apply(L2OrderBook target, BybitDecoder.Delta delta) {
        target.update(decoder.levels(delta.data(), "b", metadata, config.maxLevels()), decoder.levels(delta.data(), "a", metadata, config.maxLevels()));
    }
    private void replay() {
        if (replayScheduled || candidate == null || stopped) return;
        replayScheduled = true; long epoch = generation;
        owner.execute(() -> {
            if (epoch != generation || stopped) return;
            replayScheduled = false;
            try {
                int drained = 0;
                while (!pending.isEmpty() && drained++ < 64) {
                    var next = pending.getFirst();
                    if (!anchored) {
                        if (next.sequence() > snapshotSeq || (next.sequence() == snapshotSeq && next.updateId() != snapshotU)) {
                            failed(epoch, "snapshot anchor not found/mismatched"); return;
                        }
                        pending.removeFirst(); bufferedBytes -= next.bytes();
                        if (next.sequence() < snapshotSeq) continue;
                        update = snapshotU; sequence = snapshotSeq; fresh = next.receivedNanos(); anchored = true;
                    } else {
                        if (next.sequence() < sequence || next.updateId() <= update) { pending.removeFirst(); bufferedBytes -= next.bytes(); continue; }
                        if (next.updateId() != update + 1) { failed(epoch, "snapshot replay gap"); return; }
                        apply(candidate, next); pending.removeFirst(); bufferedBytes -= next.bytes();
                        update = next.updateId(); sequence = next.sequence(); fresh = next.receivedNanos();
                    }
                }
                if (!pending.isEmpty()) replay();
                else if (anchored) {
                    book = candidate; candidate = null; state = "SYNCED"; reason = "exact snapshot anchor + consecutive u"; attempts = 0;
                    if (timer != null) timer.cancel(false);
                }
            } catch (RuntimeException bad) { failed(epoch, "invalid replay: " + bad.getMessage()); }
        });
    }
    void tick() {
        check(); if (state.equals("SYNCED") && clock.getAsLong() - fresh > TimeUnit.MILLISECONDS.toNanos(config.staleMillis())) recover("stale Bybit book");
    }
    MarketDataAdapter.View view() {
        check(); var levels = book.view();
        boolean ready = state.equals("SYNCED") && fresh >= 0 && clock.getAsLong() - fresh <= TimeUnit.MILLISECONDS.toNanos(config.staleMillis())
                && !levels.bids().isEmpty() && !levels.asks().isEmpty();
        return new MarketDataAdapter.View(metadata, update, Math.max(0, fresh), ready, state + ": " + reason, levels, "");
    }
}
