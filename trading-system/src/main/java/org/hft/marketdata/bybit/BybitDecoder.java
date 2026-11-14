package org.hft.marketdata.bybit;

import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.*;
import org.hft.marketdata.InstrumentMetadata;
import org.hft.orderbook.L2OrderBook;
import java.math.BigDecimal;
import java.util.*;

/** Strict JSON/decimal boundary; seq is not a consecutive event counter. */
public final class BybitDecoder {
    public record Delta(String symbol, long updateId, long sequence, JsonNode data, int bytes, long receivedNanos) { }
    private final int maximum;
    private final ObjectMapper json = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(16).maxStringLength(256).maxNumberLength(30).build()).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    public BybitDecoder(int maximum) { this.maximum = maximum; }
    public JsonNode parse(byte[] bytes) {
        if (bytes.length > maximum) throw new IllegalArgumentException("Bybit JSON exceeds bound");
        try {
            JsonNode root = json.readTree(bytes);
            if (root == null || !root.isObject()) throw new IllegalArgumentException("Bybit object expected");
            return root;
        } catch (Exception e) { throw new IllegalArgumentException("invalid Bybit JSON", e); }
    }
    public static String text(JsonNode root, String name) {
        var value = root.get(name);
        if (value == null || !value.isTextual()) throw new IllegalArgumentException("Bybit string: " + name);
        return value.textValue();
    }
    public static long number(JsonNode root, String name) {
        var value = root.get(name);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 0 || value.longValue() == Long.MAX_VALUE)
            throw new IllegalArgumentException("Bybit integer: " + name);
        return value.longValue();
    }
    private static BigDecimal decimal(JsonNode root, String name) {
        String value = text(root, name);
        if (value.length() > 48 || !value.matches("[0-9]+(?:\\.[0-9]+)?")) throw new IllegalArgumentException("plain Bybit decimal required");
        return new BigDecimal(value);
    }
    public JsonNode result(byte[] bytes) {
        var root = parse(bytes);
        if (number(root, "retCode") != 0 || !root.path("result").isObject()) throw new IllegalArgumentException("Bybit REST failure");
        return root.get("result");
    }
    public InstrumentMetadata metadata(byte[] bytes, String symbol) {
        var result = result(bytes);
        if (!text(result, "category").equals("spot") || !result.path("list").isArray() || result.get("list").size() != 1)
            throw new IllegalArgumentException("Bybit Spot metadata response");
        var item = result.get("list").get(0);
        if (!text(item, "symbol").equals(symbol) || !text(item, "status").equals("Trading") || !text(item, "quoteCoin").equals("USDT"))
            throw new IllegalArgumentException("Bybit product unavailable/mismatched");
        return new InstrumentMetadata(symbol, decimal(item.path("priceFilter"), "tickSize"), decimal(item.path("lotSizeFilter"), "basePrecision"));
    }
    public Delta delta(JsonNode root, int bytes, long receivedNanos) {
        if (!text(root, "type").equals("delta")) throw new IllegalArgumentException("Bybit full stream is delta-only");
        var data = root.get("data");
        if (data == null || !data.isObject()) throw new IllegalArgumentException("Bybit data");
        String symbol = text(data, "s");
        if (!text(root, "topic").equals("orderbook.full." + symbol)) throw new IllegalArgumentException("Bybit topic/symbol mismatch");
        long u = number(data, "u"), seq = number(data, "seq");
        if (u == 0) throw new IllegalArgumentException("Bybit update ID must be positive");
        return new Delta(symbol, u, seq, data, bytes, receivedNanos);
    }
    public List<L2OrderBook.Level> levels(JsonNode data, String side, InstrumentMetadata metadata, int bound) {
        var rows = data.get(side);
        if (rows == null || !rows.isArray() || rows.size() > bound) throw new IllegalArgumentException("Bybit side/level bound");
        var levels = new ArrayList<L2OrderBook.Level>();
        for (var row : rows) {
            if (!row.isArray() || row.size() != 2 || !row.get(0).isTextual() || !row.get(1).isTextual())
                throw new IllegalArgumentException("Bybit [decimal price, decimal size] required");
            levels.add(new L2OrderBook.Level(metadata.price(row.get(0).textValue()), metadata.quantity(row.get(1).textValue())));
        }
        return List.copyOf(levels);
    }
}
