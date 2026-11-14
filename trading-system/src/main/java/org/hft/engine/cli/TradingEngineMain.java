package org.hft.engine.cli;

import org.hft.engine.ApplicationConfiguration;
import org.hft.engine.TradingApplication;

import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Offline paper by default. All order execution is explicitly SIMULATED.
 */
public final class TradingEngineMain {
    private TradingEngineMain() {
    }

    public static void main(String[] args) throws Exception {
        if (Arrays.asList(args).contains("--mode=simulation")) {
            SimulationRuntimeMain.main(Arrays.stream(args).filter(a -> !a.equals("--mode=simulation")).toArray(String[]::new));
            return;
        }
        var config = ApplicationConfiguration.load(args);
        System.out.println("Trading Engine LLT-025.2\nMode: " + config.mode() + "\nVenue: " + config.venue() + "\nSymbols: " + config.symbols()
                + "\nAccount currency: " + config.quoteCurrency() + "\nOwner EventLoops: 1\nOrder entry: SIMULATED ONLY; no authenticated APIs\nFees: 0; slippage: 0; execution: "
                + (config.mode() == ApplicationConfiguration.Mode.FIXTURE_PAPER ? "DETERMINISTIC_EXCHANGE " + config.matchingPolicy() : config.mode() == ApplicationConfiguration.Mode.LIVE_PAPER ? "MARKETABLE_ONLY observed liquidity; conservative lifetime consumption" : "NONE / SHADOW"));
        try (var app = new TradingApplication(config)) {
            var hook = new Thread(() -> {
                app.requestStop();
                try {
                    System.err.println("Shutdown: " + app.await(Duration.ofMillis(config.network().shutdownMillis() + 2000)).terminal());
                } catch (Exception bad) {
                    System.err.println("Shutdown incomplete: " + bad);
                }
            }, "trading-shutdown");
            Runtime.getRuntime().addShutdownHook(hook);
            try {
                app.start();
                var completion = app.completion();
                long next = 0;
                while (!completion.isDone()) {
                    if (System.nanoTime() >= next) {
                        print(app.status());
                        next = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(config.network().statusMillis());
                    }
                    try {
                        completion.get(200, TimeUnit.MILLISECONDS);
                    } catch (TimeoutException waiting) {
                    }
                }
                var report = app.await(Duration.ofMillis(config.network().shutdownMillis() + 2000));
                for (var checkpoint : report.checkpoints())
                    System.out.println(checkpoint.scenario() + " | SIMULATED " + checkpoint.paper());
                print(report.terminal());
                if (report.terminal().lifecycle().equals("FAILED"))
                    throw new IllegalStateException(report.terminal().diagnostic());
                if (config.mode() == ApplicationConfiguration.Mode.FIXTURE_PAPER && !report.fixtureAssertions())
                    throw new IllegalStateException("fixture assertions failed");
                if (config.mode() != ApplicationConfiguration.Mode.FIXTURE_PAPER && (!report.liveReady() || !report.readyAtShutdown()))
                    throw new IllegalStateException("LIVE did not finish with all instruments synchronized");
                if (report.terminal().paper() != null && !report.terminal().paper().oracleAgrees())
                    throw new IllegalStateException("accounting oracle mismatch");
                if (report.terminal().paper() != null && !report.terminal().paper().unresolved().isEmpty())
                    System.err.println("UNRESOLVED SIMULATED OBLIGATIONS: " + report.terminal().paper().unresolved());
                System.out.println("Fixture assertions=" + report.fixtureAssertions() + " | liveReady=" + report.liveReady());
            } finally {
                Runtime.getRuntime().removeShutdownHook(hook);
            }
        }
    }

    private static void print(TradingApplication.Status s) {
        System.out.println("Application: " + s.lifecycle() + " | " + s.venue() + " | " + s.diagnostic());
        for (var e : s.market().entrySet()) {
            var v = e.getValue();
            String bid = v.levels().bids().isEmpty() ? "" : v.metadata().priceText(v.levels().bids().getFirst().priceTicks());
            String ask = v.levels().asks().isEmpty() ? "" : v.metadata().priceText(v.levels().asks().getFirst().priceTicks());
            System.out.println(e.getKey() + " | Market=" + v.state() + " ready=" + v.ready() + " seq=" + v.sequence() + " bid=" + bid + " ask=" + ask);
        }
        if (s.paper() != null) System.out.println("SIMULATED account: " + s.paper());
        if (!s.shadow().isEmpty()) System.out.println("SHADOW: " + s.shadow());
    }
}
