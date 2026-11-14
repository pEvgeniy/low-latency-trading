package org.hft.engine;

import io.netty.channel.EventLoop;
import io.netty.channel.nio.NioEventLoopGroup;
import org.hft.marketdata.FixtureMarketDataAdapter;
import org.hft.marketdata.MarketDataAdapter;
import org.hft.marketdata.binance.BinanceMarketDataAdapter;
import org.hft.marketdata.bybit.BybitMarketDataAdapter;
import org.hft.marketdata.coinbase.CoinbaseMarketDataAdapter;
import org.hft.paper.PaperFixtureScenarios;
import org.hft.paper.PaperSession;
import org.hft.strategy.InventoryAwareStrategy;
import org.hft.strategy.InventorySnapshot;
import org.hft.strategy.MarketSnapshot;
import org.hft.strategy.QuoteDecision;
import org.hft.strategy.StrategyParameters;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * One venue, one owner. Market adapters do not know paper execution; paper never sees transport channels.
 */
@SuppressWarnings("deprecation")
public final class TradingApplication implements AutoCloseable {
    public record Status(String lifecycle, ApplicationConfiguration.Venue venue, ApplicationConfiguration.Mode mode,
                         Map<String, MarketDataAdapter.View> market, Map<String, QuoteDecision> shadow,
                         PaperSession.Report paper, String diagnostic) {
        public Status {
            market = Map.copyOf(market);
            shadow = Map.copyOf(shadow);
        }
    }

    public record Report(Status terminal, boolean fixtureAssertions, boolean liveReady, boolean readyAtShutdown,
                         List<PaperFixtureScenarios.Checkpoint> checkpoints) {
        public Report {
            checkpoints = List.copyOf(checkpoints);
        }
    }

    private final ApplicationConfiguration config;
    private final NioEventLoopGroup group = new NioEventLoopGroup(1, (ThreadFactory) r -> new Thread(r, "trading-owner"));
    private final EventLoop owner = group.next();
    private final MarketDataAdapter feed;
    private final CompletableFuture<Report> completion = new CompletableFuture<>();
    private final List<PaperFixtureScenarios.Checkpoint> checkpoints = new ArrayList<>();
    private final long origin = System.nanoTime();
    private long logical;
    private PaperSession paper;
    private ScheduledFuture<?> tick, duration, drain;
    private boolean started, stopping, readySeen, fixturePassed;
    private String lifecycle = "STARTING", failure = "";
    private volatile Status latest;

    public TradingApplication(ApplicationConfiguration config) throws Exception {
        this.config = config;
        // Files, trust stores and adapter setup outside owner. No socket until start().
        try {
            feed = config.mode() == ApplicationConfiguration.Mode.FIXTURE_PAPER ? new FixtureMarketDataAdapter(owner, config, this::now) : switch (config.venue()) {
                case BINANCE_SPOT -> new BinanceMarketDataAdapter(owner, config, this::now);
                case BYBIT_SPOT -> new BybitMarketDataAdapter(owner, config, this::now);
                case COINBASE_EXCHANGE -> new CoinbaseMarketDataAdapter(owner, config, this::now);
            };
        } catch (Exception e) {
            group.shutdownGracefully(0, config.network().shutdownMillis(), TimeUnit.MILLISECONDS);
            throw e;
        }
        latest = new Status(lifecycle, config.venue(), config.mode(), Map.of(), Map.of(), null, "startup");
    }

    private long now() {
        return config.mode() == ApplicationConfiguration.Mode.FIXTURE_PAPER ? logical : Math.max(0, System.nanoTime() - origin);
    }

    public void start() {
        owner.execute(() -> {
            if (started || stopping) return;
            started = true;
            try {
                if (config.mode() != ApplicationConfiguration.Mode.LIVE_SHADOW)
                    paper = new PaperSession(owner, config, this::now, config.mode() == ApplicationConfiguration.Mode.FIXTURE_PAPER ? PaperSession.Policy.DETERMINISTIC_EXCHANGE : PaperSession.Policy.MARKETABLE_ONLY);
                lifecycle = "RECOVERING";
                feed.start();
                if (config.mode() == ApplicationConfiguration.Mode.FIXTURE_PAPER) {
                    PaperFixtureScenarios.run(owner, config, (FixtureMarketDataAdapter) feed, paper, v -> logical = v, c -> {
                        checkpoints.add(c);
                        publish();
                    }, () -> {
                        fixturePassed = true;
                        stop0();
                    }, this::fail);
                } else {
                    tick = owner.scheduleAtFixedRate(() -> guard(() -> {
                        feed.tick();
                        if (feed.failed()) throw new IllegalStateException(feed.diagnostics());
                        if (paper != null) {
                            paper.observe(feed.views());
                            pump();
                        }
                        publish();
                    }), 0, 100, TimeUnit.MILLISECONDS);
                    if (config.network().durationSeconds() > 0)
                        duration = owner.schedule(this::stop0, config.network().durationSeconds(), TimeUnit.SECONDS);
                }
                publish();
            } catch (Throwable e) {
                fail(e);
            }
        });
    }

    private void guard(Runnable action) {
        try {
            if (!stopping) action.run();
        } catch (Throwable e) {
            fail(e);
        }
    }

    private void pump() {
        if (paper.pump() && (drain == null || drain.isDone())) drain = owner.schedule(() -> {
            drain = null;
            guard(this::pump);
        }, 0, TimeUnit.NANOSECONDS);
    }

    private void fail(Throwable e) {
        failure = e.toString();
        lifecycle = "FAILED";
        stop0();
    }

    private void publish() {
        var market = feed.views();
        boolean ready = market.size() == config.symbols().size() && market.values().stream().allMatch(MarketDataAdapter.View::ready);
        if (ready) readySeen = true;
        if (!stopping)
            lifecycle = ready && (paper == null || paper.tradingReady()) ? "ACTIVE" : readySeen ? "DEGRADED" : "RECOVERING";
        var shadow = new LinkedHashMap<String, QuoteDecision>();
        if (config.mode() == ApplicationConfiguration.Mode.LIVE_SHADOW) for (var v : market.values())
            if (!v.levels().bids().isEmpty() && !v.levels().asks().isEmpty()) {
                long bid = v.levels().bids().getFirst().priceTicks(), ask = v.levels().asks().getFirst().priceTicks();
                if (bid < ask)
                    shadow.put(v.metadata().symbol(), new InventoryAwareStrategy().evaluate(new MarketSnapshot(v.metadata().symbol(), bid, ask, v.receivedNanos(), Math.max(now(), v.receivedNanos()), v.ready()), new InventorySnapshot(0, 0, 0, 0, 0), StrategyParameters.defaults()));
            }
        latest = new Status(lifecycle, config.venue(), config.mode(), market, shadow, paper == null ? null : paper.report(), failure.isEmpty() ? feed.diagnostics() : failure);
    }

    public Status status() {
        return latest;
    }

    public CompletableFuture<Report> completion() {
        return completion.copy();
    }

    /**
     * Explicit operator action; reconnect alone never authorizes paper trading again.
     */
    public CompletableFuture<Boolean> authorizeRecovery(String operator) {
        if (operator == null || operator.isBlank()) throw new IllegalArgumentException("operator required");
        var result = new CompletableFuture<Boolean>();
        if (group.isShuttingDown()) {
            result.complete(false);
            return result;
        }
        owner.execute(() -> {
            try {
                result.complete(!stopping && paper != null && paper.reconcile(true));
            } catch (Throwable e) {
                result.completeExceptionally(e);
            }
        });
        return result;
    }

    public void requestStop() {
        if (!group.isShuttingDown()) owner.execute(this::stop0);
    }

    private void stop0() {
        if (stopping) return;
        boolean readyAtShutdown = feed.views().size() == config.symbols().size() && feed.views().values().stream().allMatch(MarketDataAdapter.View::ready);
        stopping = true;
        lifecycle = "STOPPING";
        if (tick != null) tick.cancel(false);
        if (duration != null) duration.cancel(false);
        if (drain != null) drain.cancel(false);
        try {
            if (paper != null) {
                paper.shutdown();
                int turns = 0;
                while (paper.pump() && ++turns < 64) {
                }
            }
            publish();
            feed.close();
            lifecycle = failure.isEmpty() ? "STOPPED" : "FAILED";
            latest = new Status(lifecycle, config.venue(), config.mode(), latest.market(), latest.shadow(), paper == null ? null : paper.report(), failure.isEmpty() ? "bounded shutdown; inspect unresolved orders" : failure);
        } catch (Throwable e) {
            failure = e.toString();
            lifecycle = "FAILED";
            latest = new Status(lifecycle, config.venue(), config.mode(), latest.market(), latest.shadow(), latest.paper(), failure);
            try {
                feed.close();
            } catch (Exception ignored) {
            }
        }
        var report = new Report(latest, fixturePassed, readySeen, readyAtShutdown, checkpoints);
        group.shutdownGracefully(0, config.network().shutdownMillis(), TimeUnit.MILLISECONDS).addListener(f -> {
            if (f.isSuccess()) completion.complete(report);
            else completion.completeExceptionally(f.cause());
        });
    }

    public Report await(Duration timeout) throws Exception {
        if (owner.inEventLoop()) throw new IllegalStateException("blocking owner await");
        return completion.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    public void close() throws Exception {
        requestStop();
        await(Duration.ofMillis(config.network().shutdownMillis() + 2000));
    }
}
