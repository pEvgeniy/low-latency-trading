package org.hft.marketdata.binance;

import io.netty.channel.EventLoop;
import org.hft.engine.ApplicationConfiguration;
import org.hft.marketdata.InstrumentMetadata;
import org.hft.marketdata.MarketDataAdapter;
import org.hft.marketdata.MarketDataRouter;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Preserves the existing Binance U/u synchronization implementation. Binance remains L2.
 */
public final class BinanceMarketDataAdapter implements MarketDataAdapter {
    private final EventLoop owner;
    private final ApplicationConfiguration config;
    private final LongSupplier clock;
    private final BinanceNetworkClient network;
    private MarketDataRouter router;
    private Map<String, InstrumentMetadata> metadata = Map.of();
    private boolean stopped;
    private int attempts;
    private io.netty.util.concurrent.ScheduledFuture<?> retry;
    private String reason = "STARTING";

    public BinanceMarketDataAdapter(EventLoop o, ApplicationConfiguration c, LongSupplier clock) throws Exception {
        owner = o;
        config = c;
        this.clock = clock;
        network = new BinanceNetworkClient(o, c.network(), () -> router.connected(), () -> {
            if (router != null) router.disconnected();
        }, b -> {
            if (router != null) router.frame(b);
        }, s -> reason = s);
    }

    private void check() {
        if (!owner.inEventLoop()) throw new IllegalStateException("market owner");
    }

    public void start() {
        check();
        if (stopped) return;
        if (++attempts > config.network().maxAttempts()) {
            reason = "FAILED metadata retry exhaustion";
            return;
        }
        network.metadata(bytes -> {
            try {
                metadata = new BinanceDepthDecoder(config.network().maxHttpBytes()).metadata(bytes, config.symbols());
                router = new MarketDataRouter(owner, metadata, config.network(), network::snapshot, clock);
                network.connect();
            } catch (Exception e) {
                failed(e);
            }
        }, this::failed);
    }

    private void failed(Throwable e) {
        reason = e.toString();
        retry = owner.schedule(this::start, config.network().retryMillis(), TimeUnit.MILLISECONDS);
    }

    public void tick() {
        check();
        if (router != null) router.time();
    }

    public Map<String, View> views() {
        check();
        if (router == null) return Map.of();
        var out = new LinkedHashMap<String, View>();
        for (var s : router.status())
            out.put(s.symbol(), new View(metadata.get(s.symbol()), s.lastUpdateId(), router.context(s.symbol()).freshNanos(),
                    s.bookReady(), s.state() + ": " + s.reason(), router.context(s.symbol()).book(), ""));
        return Map.copyOf(out);
    }

    public String diagnostics() {
        check();
        return reason + " | " + network.diagnostics();
    }

    public void close() {
        check();
        stopped = true;
        if (retry != null) retry.cancel(false);
        if (router != null) router.stop();
        network.close();
    }
}
