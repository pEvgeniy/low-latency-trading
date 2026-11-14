package org.hft.engine.cli;

import org.hft.engine.EngineConfiguration;
import org.hft.engine.EngineLifecycle;
import org.hft.engine.EngineReplay;
import org.hft.engine.TradingEngine;
import org.hft.matching.MatchingCommand;
import org.hft.matching.MatchingOrder;

import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

/**
 * Previous queued runtime retained as an explicit offline simulated-order scenario.
 */
public final class SimulationRuntimeMain {
    private SimulationRuntimeMain() {
    }

    public static void main(String[] args) throws Exception {
        var options = new HashMap<String, String>();
        var allowed = Set.of("journal", "resume", "replay", "queue-capacity", "journal-capacity", "batch", "idle-nanos", "shutdown-ms", "operator");
        for (String arg : args) {
            int at = arg.indexOf('=');
            if (!arg.startsWith("--") || at < 3 || !allowed.contains(arg.substring(2, at)))
                throw new IllegalArgumentException("simulation option");
            if (options.put(arg.substring(2, at), arg.substring(at + 1)) != null)
                throw new IllegalArgumentException("duplicate option");
        }
        if (options.containsKey("replay")) {
            System.out.println(EngineReplay.inspect(Path.of(options.get("replay"))));
            return;
        }
        Path path = Path.of(options.getOrDefault("journal", "build/reports/engine/simulation-" + UUID.randomUUID() + ".llt"));
        var c = new EngineConfiguration((int) n(options, "queue-capacity", 1024), (int) n(options, "journal-capacity", 4096), (int) n(options, "batch", 32),
                n(options, "idle-nanos", 50000), n(options, "shutdown-ms", 3000), path);
        Path resume = options.containsKey("resume") ? Path.of(options.get("resume")) : null;
        String operator = options.getOrDefault("operator", "simulation-operator");
        try (var engine = new TradingEngine(c, resume)) {
            var hook = new Thread(() -> {
                engine.requestStop();
                try {
                    System.err.println("Simulation shutdown: " + engine.await(Duration.ofMillis(c.shutdownMillis() + 5000)));
                } catch (Exception failure) {
                    System.err.println("Simulation shutdown incomplete: " + failure);
                }
            }, "simulation-shutdown-hook");
            Runtime.getRuntime().addShutdownHook(hook);
            try {
                waitFor(() -> engine.view().lifecycle() == EngineLifecycle.RECOVERING);
                if (resume == null) {
                    engine.external(new MatchingCommand.NewOrder("SEED-B", 1, "EXT", MatchingOrder.Side.BUY, 9990, 1000000)).get(5, TimeUnit.SECONDS);
                    engine.external(new MatchingCommand.NewOrder("SEED-A", 2, "EXT", MatchingOrder.Side.SELL, 10010, 1000000)).get(5, TimeUnit.SECONDS);
                    waitFor(() -> engine.view().marketApplied() >= 2);
                }
                recover(engine, operator);
                engine.evaluate().get(5, TimeUnit.SECONDS);
                if (resume == null) {
                    waitFor(() -> engine.view().ownApplied() >= 2);
                    engine.external(new MatchingCommand.NewOrder("TAKER", 3, "EXT", MatchingOrder.Side.SELL, 9980, 4)).get(5, TimeUnit.SECONDS);
                    waitFor(() -> engine.view().ownApplied() >= 3);
                    engine.dropNextMarketPacket();
                    engine.external(new MatchingCommand.NewOrder("GAP-1", 4, "EXT", MatchingOrder.Side.BUY, 9800, 10)).get(5, TimeUnit.SECONDS);
                    engine.external(new MatchingCommand.NewOrder("GAP-2", 5, "EXT", MatchingOrder.Side.BUY, 9790, 10)).get(5, TimeUnit.SECONDS);
                    waitFor(() -> engine.view().lifecycle() == EngineLifecycle.DEGRADED);
                    recover(engine, operator);
                }
                engine.requestStop();
                var report = engine.await(Duration.ofMillis(c.shutdownMillis() + 5000));
                System.out.println("SIMULATION " + report);
                var replay = EngineReplay.inspect(path);
                if (!replay.clean() || !replay.checksum().equals(report.checksum()) || !replay.executionJournalConsistent())
                    throw new IllegalStateException("simulation replay");
            } finally {
                Runtime.getRuntime().removeShutdownHook(hook);
            }
        }
    }

    private static void recover(TradingEngine engine, String operator) throws Exception {
        engine.recover().get(5, TimeUnit.SECONDS);
        waitFor(() -> engine.view().recovered());
        engine.authorize(operator, true).get(5, TimeUnit.SECONDS);
        waitFor(() -> engine.view().lifecycle() == EngineLifecycle.ACTIVE);
    }

    private static void waitFor(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= deadline) throw new IllegalStateException("simulation deadline");
            LockSupport.parkNanos(100000);
        }
    }

    private static long n(Map<String, String> o, String key, long fallback) {
        return Long.parseLong(o.getOrDefault(key, Long.toString(fallback)));
    }
}
