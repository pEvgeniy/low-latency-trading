package org.hft.engine;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Startup-only configuration; no file reads on the owner EventLoop. */
public record NettyConfiguration(Mode mode, List<String> symbols, int snapshotLimit, int maxFrameBytes,
        int maxHttpBytes, int maxBufferedUpdates, long maxBufferedBytes, int maxLevels, int maxAttempts,
        long requestTimeoutMillis, long retryMillis, long staleMillis, long statusMillis,
        long shutdownMillis, long durationSeconds, long hypotheticalInventory) {
    public enum Mode { FIXTURE_REPLAY, LIVE_READ_ONLY }
    public NettyConfiguration {
        symbols = List.copyOf(symbols);
        if (symbols.isEmpty() || symbols.size() > 20 || new HashSet<>(symbols).size() != symbols.size()
                || symbols.stream().anyMatch(s -> !s.matches("[A-Z0-9][A-Z0-9-]{1,19}"))
                || snapshotLimit < 1 || snapshotLimit > 5000 || maxFrameBytes < 128 || maxFrameBytes > 4_194_304
                || maxHttpBytes < 128 || maxHttpBytes > 67_108_864 || maxBufferedUpdates < 1 || maxBufferedUpdates > 10000
                || maxBufferedBytes < 128 || maxBufferedBytes > 67_108_864 || maxLevels < 1 || maxLevels > 20000
                || maxAttempts < 1 || maxAttempts > 10 || requestTimeoutMillis < 100 || requestTimeoutMillis > 30000
                || retryMillis < 10 || retryMillis > 10000 || staleMillis < 10 || staleMillis > 60000
                || statusMillis < 100 || shutdownMillis < 100 || shutdownMillis > 10000 || durationSeconds < 0 || durationSeconds > 86400
                || hypotheticalInventory < -100 || hypotheticalInventory > 100 || mode == null)
            throw new IllegalArgumentException("invalid/beyond-bound runtime configuration");
    }
    public static NettyConfiguration load(String[] args) throws IOException {
        var values = new Properties();
        try (var in = NettyConfiguration.class.getResourceAsStream("/trading-engine.properties")) {
            if (in == null) throw new IOException("missing trading-engine.properties");
            values.load(in);
        }
        for (String arg : args) if (arg.startsWith("--config=")) {
            try (var in = Files.newInputStream(Path.of(arg.substring(9)))) { values.load(in); }
        }
        for (String arg : args) {
            int at = arg.indexOf('=');
            if (!arg.startsWith("--") || at < 3) throw new IllegalArgumentException("expected --name=value");
            String name = arg.substring(2, at), value = arg.substring(at + 1);
            switch (name) {
                case "config" -> { }
                case "mode" -> values.setProperty("app.mode", switch (value) {
                    case "fixture" -> "FIXTURE_REPLAY"; case "live" -> "LIVE_READ_ONLY";
                    default -> throw new IllegalArgumentException("mode must be fixture/live");
                });
                case "venue" -> { if (!value.equals("binance-spot")) throw new IllegalArgumentException("venue"); }
                case "symbols" -> values.setProperty("market.symbols", value);
                case "duration-seconds" -> values.setProperty("app.durationSeconds", value);
                default -> throw new IllegalArgumentException("unknown option: " + name);
            }
        }
        if (!values.getProperty("trading.realOrdersEnabled", "false").equals("false")
                || !values.getProperty("strategy.mode", "SHADOW").equals("SHADOW")
                || !values.getProperty("netty.eventLoopThreads", "1").equals("1")
                || !values.getProperty("market.venue", "BINANCE_SPOT").equals("BINANCE_SPOT")
                || !values.getProperty("market.depthUpdateSpeed", "100ms").equals("100ms"))
            throw new IllegalArgumentException("only read-only Binance shadow mode with one EventLoop is supported");
        return new NettyConfiguration(Mode.valueOf(values.getProperty("app.mode")),
                Arrays.stream(values.getProperty("market.symbols").split(",", -1)).map(String::trim).toList(),
                integer(values,"market.snapshotLimit",1000), integer(values,"market.maxFrameBytes",1048576),
                integer(values,"market.maxHttpBytes",2097152), integer(values,"market.maxBufferedUpdatesPerSymbol",10000),
                number(values,"market.maxBufferedBytesPerSymbol",8388608), integer(values,"market.maxPriceLevelsPerSide",20000),
                integer(values,"market.maxAttempts",4), number(values,"market.snapshotTimeoutMillis",5000),
                number(values,"market.retryMillis",1000), number(values,"market.staleMillis",3000),
                number(values,"diagnostics.statusMillis",5000), number(values,"app.shutdownMillis",3000),
                number(values,"app.durationSeconds",0), number(values,"strategy.hypotheticalInventory",0));
    }
    private static int integer(Properties p,String key,int fallback) { return Math.toIntExact(number(p,key,fallback)); }
    private static long number(Properties p,String key,long fallback) { return Long.parseLong(p.getProperty(key,Long.toString(fallback))); }
}
