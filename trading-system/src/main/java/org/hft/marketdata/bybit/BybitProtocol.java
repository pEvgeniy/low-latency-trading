package org.hft.marketdata.bybit;

import org.hft.marketdata.transport.PublicMarketDataClient;
import java.net.URI;
import java.util.List;

/** Public Spot V5 only. Full orderbook is aggregated L2, never L3. */
public final class BybitProtocol implements PublicMarketDataClient.Protocol {
    public URI websocket() { return URI.create("wss://stream.bybit.com"); }
    public URI rest() { return URI.create("https://api.bybit.com"); }
    public String websocketPath(List<String> symbols) { return "/v5/public/spot"; }
    public String metadataPath(List<String> symbols) {
        if (symbols.size() != 1) throw new IllegalArgumentException("one product per metadata request");
        return "/v5/market/instruments-info?category=spot&symbol=" + symbols.getFirst();
    }
    public String snapshotPath(String symbol, int ignored) {
        return "/v5/market/full_orderbook?category=spot&symbol=" + symbol;
    }
    public String subscription(List<String> symbols) {
        if (symbols.isEmpty() || symbols.size() > 10) throw new IllegalArgumentException("Bybit Spot topic bound");
        return "{\"op\":\"subscribe\",\"req_id\":\"market-books\",\"args\":["
                + String.join(",", symbols.stream().map(s -> "\"orderbook.full." + s + "\"").toList()) + "]}";
    }
    public String heartbeat() { return "{\"op\":\"ping\"}"; }
}
