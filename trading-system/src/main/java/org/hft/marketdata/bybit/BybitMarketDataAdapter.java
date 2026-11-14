package org.hft.marketdata.bybit;

import io.netty.channel.EventLoop;
import io.netty.util.concurrent.ScheduledFuture;
import org.hft.engine.ApplicationConfiguration;
import org.hft.marketdata.*;
import org.hft.marketdata.transport.PublicMarketDataClient;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.*;

/** Public Bybit Spot L2; execution remains in the existing separate paper pipeline. */
public final class BybitMarketDataAdapter implements MarketDataAdapter {
    public record Bootstrap(InstrumentMetadata metadata, byte[] snapshot) { }
    @FunctionalInterface public interface BootstrapSource {
        void request(String symbol, long generation, Consumer<Bootstrap> success, Consumer<Throwable> error);
    }
    private final EventLoop owner;
    private final ApplicationConfiguration config;
    private final LongSupplier clock;
    private final BybitDecoder decoder;
    private final PublicMarketDataClient network;
    private final BootstrapSource source;
    private final Map<String,InstrumentMetadata> metadata = new LinkedHashMap<>();
    private final Map<String,BybitBookContext> contexts = new LinkedHashMap<>();
    private ScheduledFuture<?> retry, subscriptionDeadline;
    private int attempts;
    private boolean stopped, fatal;
    private String diagnostic = "STARTING";

    public BybitMarketDataAdapter(EventLoop owner, ApplicationConfiguration config, LongSupplier clock) throws Exception {
        this.owner = owner; this.config = config; this.clock = clock; decoder = new BybitDecoder(config.network().maxHttpBytes());
        network = new PublicMarketDataClient(owner, config.network(), new BybitProtocol(), this::connected, this::disconnected,
                this::acceptFrame, message -> { diagnostic = message; if (message.contains("retry exhaustion")) fatal = true; });
        source = (symbol, generation, success, error) -> network.productMetadata(symbol, bytes -> {
            try {
                var current = decoder.metadata(bytes, symbol);
                network.snapshot(symbol, generation, body -> success.accept(new Bootstrap(current, body)), error);
            } catch (RuntimeException bad) { error.accept(bad); }
        }, error);
    }
    /** Detached startup metadata and explicit local source: tests/fixtures cannot open sockets. */
    public BybitMarketDataAdapter(EventLoop owner, ApplicationConfiguration config, LongSupplier clock,
                                  Map<String,byte[]> products, BootstrapSource source) {
        this.owner = owner; this.config = config; this.clock = clock; this.source = source;
        decoder = new BybitDecoder(config.network().maxHttpBytes()); network = null;
        for (String symbol : config.symbols()) metadata.put(symbol, decoder.metadata(Objects.requireNonNull(products.get(symbol)), symbol));
    }
    private void check() { if (!owner.inEventLoop()) throw new IllegalStateException("Bybit adapter outside trading owner"); }
    public void start() {
        check(); if (stopped) return;
        if (network == null) { install(); connected(); acknowledge(); }
        else loadMetadata();
    }
    private void install() {
        contexts.clear();
        for (String symbol : config.symbols()) contexts.put(symbol, new BybitBookContext(owner, metadata.get(symbol), config.network(), decoder, source, clock));
    }
    private void loadMetadata() {
        if (stopped) return;
        if (++attempts > config.network().maxAttempts()) { fatal = true; diagnostic = "FAILED Bybit metadata retry exhaustion"; return; }
        for (String symbol : config.symbols()) if (!metadata.containsKey(symbol)) network.productMetadata(symbol, bytes -> {
            if (stopped) return;
            try {
                metadata.put(symbol, decoder.metadata(bytes, symbol));
                if (metadata.size() == config.symbols().size()) { if (retry != null) retry.cancel(false); install(); network.connect(); }
            } catch (RuntimeException bad) { metadataFailed(bad); }
        }, this::metadataFailed);
    }
    private void metadataFailed(Throwable bad) {
        diagnostic = "Bybit metadata: " + bad;
        if (retry == null || retry.isDone()) retry = owner.schedule(() -> { retry = null; loadMetadata(); }, config.network().retryMillis(), TimeUnit.MILLISECONDS);
    }
    private void connected() {
        check(); if (stopped) return;
        diagnostic = "Bybit WSS connected; awaiting subscription";
        contexts.values().forEach(BybitBookContext::connected);
        subscriptionDeadline = owner.schedule(() -> { fatal = true; diagnostic = "FAILED Bybit subscription acknowledgement timeout"; contexts.values().forEach(c -> c.invalid(diagnostic)); },
                config.network().requestTimeoutMillis(), TimeUnit.MILLISECONDS);
    }
    private void acknowledge() {
        if (subscriptionDeadline != null) subscriptionDeadline.cancel(false);
        diagnostic = "Bybit full L2 subscribed; awaiting exact snapshot anchor";
        contexts.values().forEach(BybitBookContext::subscribed);
    }
    private void disconnected() {
        check(); if (subscriptionDeadline != null) subscriptionDeadline.cancel(false);
        contexts.values().forEach(BybitBookContext::disconnected);
        if (!stopped) diagnostic = "Bybit disconnected";
    }
    public void acceptFrame(byte[] bytes) {
        check(); if (stopped || fatal) return;
        String symbol = "";
        try {
            if (bytes.length > config.network().maxFrameBytes()) throw new IllegalArgumentException("Bybit frame size");
            var root = decoder.parse(bytes);
            if (root.has("op")) {
                String op = BybitDecoder.text(root, "op");
                if (op.equals("subscribe")) {
                    if (!root.path("success").isBoolean() || !root.path("success").booleanValue()) {
                        fatal = true; diagnostic = "FAILED Bybit subscription rejected";
                        contexts.values().forEach(c -> c.invalid(diagnostic)); return;
                    }
                    if (root.has("req_id") && !root.path("req_id").asText().equals("market-books")) throw new IllegalArgumentException("Bybit subscription correlation");
                    acknowledge(); return;
                }
                if (op.equals("ping") || op.equals("pong")) return;
                throw new IllegalArgumentException("unexpected Bybit control response");
            }
            symbol = root.path("data").path("s").asText();
            if (!contexts.containsKey(symbol)) throw new IllegalArgumentException("unconfigured Bybit symbol");
            var delta = decoder.delta(root, bytes.length, clock.getAsLong());
            contexts.get(symbol).delta(delta);
        } catch (RuntimeException bad) {
            diagnostic = "invalid Bybit frame: " + bad.getMessage();
            if (contexts.containsKey(symbol)) contexts.get(symbol).invalid(diagnostic);
            else contexts.values().forEach(c -> c.invalid(diagnostic));
        }
    }
    public void tick() { check(); contexts.values().forEach(BybitBookContext::tick); }
    public Map<String,View> views() {
        check(); var out = new LinkedHashMap<String,View>(); contexts.forEach((symbol, context) -> out.put(symbol, context.view())); return Map.copyOf(out);
    }
    public String diagnostics() { check(); return diagnostic + (network == null ? " | fixture" : " | " + network.diagnostics()); }
    public boolean failed() { check(); return fatal; }
    public void close() {
        check(); if (stopped) return; stopped = true;
        if (retry != null) retry.cancel(false); if (subscriptionDeadline != null) subscriptionDeadline.cancel(false);
        contexts.values().forEach(BybitBookContext::stop); if (network != null) network.close();
    }
}
