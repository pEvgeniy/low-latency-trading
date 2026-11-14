package org.hft.marketdata.coinbase;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.netty.channel.EventLoop;
import io.netty.util.concurrent.ScheduledFuture;
import org.hft.engine.ApplicationConfiguration;
import org.hft.marketdata.InstrumentMetadata;
import org.hft.marketdata.MarketDataAdapter;
import org.hft.marketdata.MarketDataRouter;
import org.hft.marketdata.transport.PublicMarketDataClient;

import java.math.BigDecimal;
import java.net.URI;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Coinbase Exchange public FULL channel reconstructs L3; no authenticated endpoints exist.
 */
public final class CoinbaseMarketDataAdapter implements MarketDataAdapter {
    public static final PublicMarketDataClient.Protocol PROTOCOL = new PublicMarketDataClient.Protocol() {
        public URI websocket() {
            return URI.create("wss://ws-feed.exchange.coinbase.com");
        }

        public URI rest() {
            return URI.create("https://api.exchange.coinbase.com");
        }

        public String websocketPath(List<String> symbols) {
            return "/";
        }

        public String metadataPath(List<String> symbols) {
            if (symbols.size() != 1) throw new IllegalArgumentException("one product metadata request");
            return "/products/" + symbols.getFirst();
        }

        public String snapshotPath(String symbol, int limit) {
            return "/products/" + symbol + "/book?level=3";
        }

        public String subscription(List<String> symbols) {
            return "{\"type\":\"subscribe\",\"product_ids\":[" + String.join(",", symbols.stream().map(s -> "\"" + s + "\"").toList()) + "],\"channels\":[\"full\",\"heartbeat\"]}";
        }
    };
    private final EventLoop owner;
    private final ApplicationConfiguration config;
    private final LongSupplier clock;
    private final PublicMarketDataClient network;
    private final byte[] fixtureProducts;
    private final MarketDataRouter.SnapshotSource snapshots;
    private final ObjectMapper json = new ObjectMapper(JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(20).maxStringLength(256).maxNumberLength(30).build()).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final Map<String, Context> contexts = new LinkedHashMap<>();
    private boolean stopped, connected, fatal, subscribed;
    private int metadataAttempts;
    private String diagnostic = "STARTING";
    private ScheduledFuture<?> metadataRetry;
    private final Map<String, JsonNode> products = new LinkedHashMap<>();

    private final class Context {
        final InstrumentMetadata metadata;
        CoinbaseL3Book book, candidate;
        final ArrayDeque<JsonNode> pending = new ArrayDeque<>();
        long sequence, generation, fresh = -1, bytes;
        int attempts;
        String state = "BUFFERING", reason = "bootstrap";
        boolean bridged, replaying, building;
        ScheduledFuture<?> timer;

        Context(InstrumentMetadata m) {
            metadata = m;
            book = new CoinbaseL3Book(m, 200000);
        }

        void invalidate(String why) {
            generation++;
            candidate = null;
            pending.clear();
            bytes = 0;
            state = "DESYNCHRONIZED";
            reason = why;
            replaying = false;
            building = false;
            if (timer != null) timer.cancel(false);
        }

        void recover(String why) {
            invalidate(why);
            if (connected && !stopped) request();
        }

        void request() {
            if (++attempts > config.network().maxAttempts()) {
                state = "FAILED";
                reason = "snapshot retry exhaustion";
                return;
            }
            state = "SNAPSHOT_REQUESTED";
            long epoch = ++generation;
            timer = owner.schedule(() -> failed(epoch, "snapshot/bridge timeout"), config.network().requestTimeoutMillis(), TimeUnit.MILLISECONDS);
            snapshots.request(metadata.symbol(), epoch, b -> {
                        if (owner.inEventLoop()) snapshot(epoch, b);
                        else {
                            byte[] copy = b.clone();
                            owner.execute(() -> snapshot(epoch, copy));
                        }
                    },
                    e -> {
                        if (owner.inEventLoop()) failed(epoch, e.toString());
                        else owner.execute(() -> failed(epoch, e.toString()));
                    });
        }

        void failed(long epoch, String why) {
            if (stopped || epoch != generation) return;
            invalidate(why);
            state = "RECOVERING";
            timer = owner.schedule(() -> {
                if (connected && !stopped) request();
            }, config.network().retryMillis(), TimeUnit.MILLISECONDS);
        }

        void event(JsonNode e, int length) {
            if (state.equals("FAILED")) return;
            long seq = number(e, "sequence");
            if (state.equals("SYNCED")) {
                if (seq <= sequence) return;
                if (seq != sequence + 1) {
                    attempts = 0;
                    recover("sequence gap " + sequence + " -> " + seq);
                    buffer(e, length);
                    return;
                }
                try {
                    book.apply(e);
                    sequence = seq;
                    fresh = clock.getAsLong();
                } catch (RuntimeException bad) {
                    attempts = 0;
                    recover("invalid L3 event: " + bad);
                }
            } else {
                buffer(e, length);
                if (candidate != null && !building) replay();
            }
        }

        void buffer(JsonNode e, int length) {
            if (pending.size() >= config.network().maxBufferedUpdates() || bytes + length > config.network().maxBufferedBytes()) {
                invalidate("bounded L3 buffer overflow");
                state = "FAILED";
                return;
            }
            // Decoder owns this detached tree; it never escapes or changes after enqueue.
            pending.addLast(e);
            bytes += length;
        }

        void snapshot(long epoch, byte[] data) {
            if (stopped || epoch != generation) return;
            try {
                JsonNode root = parse(data);
                if (root.path("auction_mode").asBoolean(false))
                    throw new IllegalArgumentException("auction book not actionable");
                long seq = number(root, "sequence");
                var rows = new ArrayList<JsonNode>();
                for (String side : List.of("bids", "asks")) {
                    JsonNode levels = root.get(side);
                    if (levels == null || !levels.isArray()) throw new IllegalArgumentException("snapshot side");
                    if (rows.size() + levels.size() > 200000)
                        throw new IllegalArgumentException("L3 snapshot order bound");
                    for (JsonNode row : levels) {
                        if (!row.isArray() || row.size() != 3 || !row.get(0).isTextual() || !row.get(1).isTextual() || !row.get(2).isTextual())
                            throw new IllegalArgumentException("L3 row requires decimal strings and UUID");
                        rows.add(row);
                    }
                }
                candidate = new CoinbaseL3Book(metadata, 200000);
                state = "REPLAYING";
                bridged = false;
                building = true;
                build(epoch, seq, rows, root.get("bids").size(), 0);
            } catch (Exception bad) {
                failed(epoch, "snapshot: " + bad);
            }
        }

        void build(long epoch, long seq, List<JsonNode> rows, int bidCount, int offset) {
            if (epoch != generation || stopped) return;
            try {
                int end = Math.min(rows.size(), offset + 64);
                for (int i = offset; i < end; i++) {
                    JsonNode r = rows.get(i);
                    candidate.add(r.get(2).asText(), i < bidCount ? "buy" : "sell", r.get(0).asText(), r.get(1).asText());
                }
                if (end < rows.size()) {
                    owner.execute(() -> build(epoch, seq, rows, bidCount, end));
                    return;
                }
                sequence = seq;
                building = false;
                replay();
            } catch (RuntimeException bad) {
                failed(epoch, "snapshot build: " + bad);
            }
        }

        void replay() {
            if (replaying || candidate == null || stopped) return;
            replaying = true;
            long epoch = generation;
            owner.execute(() -> {
                if (epoch != generation || stopped) return;
                replaying = false;
                try {
                    int drained = 0;
                    while (!pending.isEmpty() && drained++ < 64) {
                        JsonNode e = pending.removeFirst(); // byte accounting deliberately conservative until drained.
                        long seq = number(e, "sequence");
                        if (seq <= sequence) continue;
                        if (seq != sequence + 1) throw new IllegalArgumentException("bootstrap gap");
                        candidate.apply(e);
                        sequence = seq;
                        bridged = true;
                        fresh = clock.getAsLong();
                    }
                    if (!pending.isEmpty()) replay();
                    else {
                        bytes = 0;
                        if (bridged) {
                            book = candidate;
                            candidate = null;
                            state = "SYNCED";
                            reason = "snapshot + contiguous full events";
                            attempts = 0;
                            if (timer != null) timer.cancel(false);
                        }
                    }
                } catch (RuntimeException bad) {
                    failed(epoch, "snapshot replay: " + bad);
                }
            });
        }

        View view() {
            var levels = book.levels(100);
            boolean ready = state.equals("SYNCED") && fresh >= 0 && clock.getAsLong() - fresh <= TimeUnit.MILLISECONDS.toNanos(config.network().staleMillis())
                    && !levels.bids().isEmpty() && !levels.asks().isEmpty() && levels.bids().getFirst().priceTicks() < levels.asks().getFirst().priceTicks();
            // Full canonical checksums are requested only by offline tests, never on a live tick.
            return new View(metadata, sequence, Math.max(0, fresh), ready, state + ": " + reason, levels, fixtureProducts == null ? "" : book.checksum());
        }
    }

    public CoinbaseMarketDataAdapter(EventLoop owner, ApplicationConfiguration config, LongSupplier clock) throws Exception {
        this(owner, config, clock, CoinbaseMarketDataCredentials.environment());
    }

    public CoinbaseMarketDataAdapter(EventLoop owner, ApplicationConfiguration config, LongSupplier clock, CoinbaseMarketDataCredentials credentials) throws Exception {
        this.owner = owner;
        this.config = config;
        this.clock = clock;
        fixtureProducts = null;
        var authenticated = new PublicMarketDataClient.Protocol() {
            public URI websocket() {
                return PROTOCOL.websocket();
            }

            public URI rest() {
                return PROTOCOL.rest();
            }

            public String websocketPath(List<String> s) {
                return PROTOCOL.websocketPath(s);
            }

            public String metadataPath(List<String> s) {
                return PROTOCOL.metadataPath(s);
            }

            public String snapshotPath(String s, int limit) {
                return PROTOCOL.snapshotPath(s, limit);
            }

            public String subscription(List<String> s) {
                return credentials.subscription(s);
            }
        };
        network = new PublicMarketDataClient(owner, config.network(), authenticated, this::connected, this::disconnected, this::acceptFrame, s -> diagnostic = s);
        snapshots = network::snapshot;
    }

    public CoinbaseMarketDataAdapter(EventLoop owner, ApplicationConfiguration config, LongSupplier clock, byte[] products, MarketDataRouter.SnapshotSource snapshots) {
        this.owner = owner;
        this.config = config;
        this.clock = clock;
        this.fixtureProducts = products.clone();
        this.snapshots = snapshots;
        network = null;
    }

    private void check() {
        if (!owner.inEventLoop()) throw new IllegalStateException("outside market owner");
    }

    public void start() {
        check();
        if (fixtureProducts != null) {
            install(fixtureProducts);
            connected();
            subscribed();
        } else metadata();
    }

    private void metadata() {
        if (stopped) return;
        if (++metadataAttempts > config.network().maxAttempts()) {
            diagnostic = "FAILED metadata retry exhaustion";
            return;
        }
        for (String symbol : config.symbols())
            if (!products.containsKey(symbol)) network.productMetadata(symbol, bytes -> {
                try {
                    var product = parse(bytes);
                    if (!product.path("id").asText().equals(symbol))
                        throw new IllegalArgumentException("metadata symbol mismatch");
                    products.put(symbol, product);
                    if (products.size() == config.symbols().size()) {
                        if (metadataRetry != null) metadataRetry.cancel(false);
                        var all = json.createArrayNode();
                        products.values().forEach(all::add);
                        install(json.writeValueAsBytes(all));
                        network.connect();
                    }
                } catch (Exception bad) {
                    metadataFailed(bad);
                }
            }, this::metadataFailed);
    }

    private void install(byte[] bytes) {
        try {
            var root = parse(bytes);
            if (!root.isArray()) throw new IllegalArgumentException("products array");
            for (String symbol : config.symbols()) {
                JsonNode found = null;
                for (JsonNode p : root)
                    if (p.path("id").asText().equals(symbol)) {
                        found = p;
                        break;
                    }
                if (found == null || !found.path("status").asText().equals("online") || found.path("trading_disabled").asBoolean())
                    throw new IllegalArgumentException("product unavailable: " + symbol);
                contexts.put(symbol, new Context(new InstrumentMetadata(symbol, new BigDecimal(CoinbaseL3Book.text(found, "quote_increment")), new BigDecimal(CoinbaseL3Book.text(found, "base_increment")))));
            }
        } catch (Exception bad) {
            throw new IllegalArgumentException("metadata", bad);
        }
    }

    private void metadataFailed(Throwable e) {
        diagnostic = "metadata: " + e;
        if (metadataRetry == null || metadataRetry.isDone()) metadataRetry = owner.schedule(() -> {
            metadataRetry = null;
            metadata();
        }, config.network().retryMillis(), TimeUnit.MILLISECONDS);
    }

    private void connected() {
        connected = true;
        subscribed = false;
        diagnostic = "WSS connected; awaiting FULL subscription acknowledgement";
        for (var c : contexts.values()) {
            c.attempts = 0;
            c.invalidate("await subscription acknowledgement");
        }
    }

    private void subscribed() {
        if (subscribed) return;
        subscribed = true;
        diagnostic = "FULL L3 subscription accepted";
        for (var c : contexts.values()) c.request();
    }

    private void disconnected() {
        connected = false;
        subscribed = false;
        for (var c : contexts.values()) c.invalidate("disconnect");
    }

    private JsonNode parse(byte[] bytes) throws Exception {
        if (bytes.length > config.network().maxHttpBytes()) throw new IllegalArgumentException("JSON size");
        return json.readTree(bytes);
    }

    private static long number(JsonNode n, String key) {
        var v = n.get(key);
        if (v == null || !v.isIntegralNumber() || !v.canConvertToLong() || v.longValue() < 0 || v.longValue() == Long.MAX_VALUE)
            throw new IllegalArgumentException("sequence");
        return v.longValue();
    }

    public void acceptFrame(byte[] bytes) {
        check();
        if (stopped) return;
        String symbol = "";
        try {
            var e = parse(bytes);
            String type = CoinbaseL3Book.text(e, "type");
            if (type.equals("subscriptions")) {
                var accepted = new HashSet<String>();
                for (var channel : e.path("channels"))
                    if (channel.path("name").asText().equals("full"))
                        for (var product : channel.path("product_ids")) accepted.add(product.asText());
                if (!accepted.containsAll(config.symbols()))
                    throw new IllegalArgumentException("FULL subscription missing configured products");
                subscribed();
                return;
            }
            if (type.equals("error")) {
                fatal = true;
                diagnostic = "FAILED Coinbase subscription rejected; check Exchange market-data credentials, permissions and clock";
                for (var c : contexts.values()) c.invalidate(diagnostic);
                if (network != null) network.close();
                return;
            }
            symbol = CoinbaseL3Book.text(e, "product_id");
            var c = contexts.get(symbol);
            if (c == null) return;
            if (type.equals("heartbeat")) {
                long seq = number(e, "sequence");
                if (c.state.equals("SYNCED") && seq > c.sequence) {
                    c.attempts = 0;
                    c.recover("heartbeat proves missed full events");
                }
                return;
            }
            c.event(e, bytes.length);
        } catch (Exception bad) {
            diagnostic = "invalid frame: " + bad;
            var c = contexts.get(symbol);
            if (c != null) c.failed(c.generation, diagnostic);
            else for (var ctx : contexts.values()) ctx.failed(ctx.generation, diagnostic);
        }
    }

    public void tick() {
        check();
        for (var c : contexts.values())
            if (c.state.equals("SYNCED") && !c.view().ready()) {
                c.attempts = 0;
                c.recover("stale/crossed book");
            }
    }

    public Map<String, View> views() {
        check();
        var out = new LinkedHashMap<String, View>();
        contexts.forEach((s, c) -> out.put(s, c.view()));
        return Map.copyOf(out);
    }

    public String diagnostics() {
        check();
        return diagnostic + (network == null ? " | fixture" : " | " + network.diagnostics());
    }

    public boolean failed() {
        check();
        return fatal || diagnostic.startsWith("FAILED");
    }

    public void close() {
        check();
        stopped = true;
        if (metadataRetry != null) metadataRetry.cancel(false);
        contexts.values().forEach(c -> c.invalidate("STOPPED"));
        if (network != null) network.close();
    }
}
