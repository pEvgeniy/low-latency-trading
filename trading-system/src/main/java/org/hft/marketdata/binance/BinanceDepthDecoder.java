package org.hft.marketdata.binance;

import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.*;
import org.hft.marketdata.InstrumentMetadata;
import org.hft.orderbook.L2OrderBook.Level;
import java.math.BigDecimal;
import java.util.*;

/** Bounded JSON parsing to detached immutable values; caller retains no ByteBuf. */
public final class BinanceDepthDecoder {
    public record Update(String symbol,long first,long last,long exchangeMillis,long receivedNanos,
                         int wireBytes,List<Level> bids,List<Level> asks) {
        public Update { bids=List.copyOf(bids); asks=List.copyOf(asks); if(first<=0||last<first||last==Long.MAX_VALUE||exchangeMillis<0||receivedNanos<0||wireBytes<1) throw new IllegalArgumentException("depth sequence/time/bytes"); }
    }
    public record Snapshot(long last,List<Level> bids,List<Level> asks) {
        public Snapshot { bids=List.copyOf(bids); asks=List.copyOf(asks); if(last<0||last==Long.MAX_VALUE)throw new IllegalArgumentException("snapshot sequence"); }
    }
    public static final class Invalid extends IllegalArgumentException {
        private final String symbol;
        public Invalid(String symbol,String message) { super(message); this.symbol=symbol; }
        public String symbol() { return symbol; }
    }
    private final ObjectMapper json;
    private final int maximum;
    public BinanceDepthDecoder(int maximum) {
        this.maximum=maximum;
        json=new ObjectMapper(JsonFactory.builder().streamReadConstraints(StreamReadConstraints.builder()
                .maxNestingDepth(20).maxStringLength(maximum).maxNumberLength(48).build())
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());
        json.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }
    private JsonNode tree(byte[] bytes) {
        if(bytes.length>maximum)throw new Invalid("","JSON payload exceeds bound");
        try { var value=json.readTree(bytes); if(value==null||!value.isObject())throw new IllegalArgumentException("JSON object required"); return value; }
        catch(Exception e) { throw new Invalid("","invalid JSON: "+e.getMessage()); }
    }
    public Update update(byte[] bytes,Map<String,InstrumentMetadata> instruments,long receivedNanos) {
        var root=tree(bytes); var data=root.path("data");
        if(root.path("e").asText().equals("serverShutdown")||data.path("e").asText().equals("serverShutdown"))throw new Invalid("","serverShutdown");
        String symbol=data.path("s").asText("");
        try {
            if(!data.path("e").asText().equals("depthUpdate"))throw new IllegalArgumentException("expected combined depthUpdate");
            var metadata=instruments.get(symbol);
            if(metadata==null)throw new Invalid(symbol,"unknown symbol");
            if(!root.path("stream").asText().equals(symbol.toLowerCase(Locale.ROOT)+"@depth@100ms"))throw new IllegalArgumentException("stream/payload mismatch");
            return new Update(symbol,id(data,"U"),id(data,"u"),id(data,"E"),receivedNanos,bytes.length,
                    levels(data.path("b"),metadata),levels(data.path("a"),metadata));
        }catch(Invalid e){throw e;}catch(RuntimeException e){throw new Invalid(symbol,"invalid depth: "+e.getMessage());}
    }
    public Snapshot snapshot(byte[] bytes,InstrumentMetadata metadata) {
        var root=tree(bytes);
        return new Snapshot(id(root,"lastUpdateId"),levels(root.path("bids"),metadata),levels(root.path("asks"),metadata));
    }
    public Map<String,InstrumentMetadata> metadata(byte[] bytes,List<String> requested) {
        var root=tree(bytes); var symbols=root.path("symbols"); if(!symbols.isArray())throw new IllegalArgumentException("exchangeInfo symbols");
        var result=new LinkedHashMap<String,InstrumentMetadata>();
        for(var item:symbols) {
            String symbol=item.path("symbol").asText(); if(!requested.contains(symbol))continue;
            if(!item.path("status").asText().equals("TRADING"))throw new IllegalArgumentException("symbol not TRADING: "+symbol);
            BigDecimal tick=null,step=null;
            for(var filter:item.path("filters")) {
                if(filter.path("filterType").asText().equals("PRICE_FILTER"))tick=decimal(filter.path("tickSize"));
                if(filter.path("filterType").asText().equals("LOT_SIZE"))step=decimal(filter.path("stepSize"));
            }
            if(result.put(symbol,new InstrumentMetadata(symbol,tick,step))!=null)throw new IllegalArgumentException("duplicate metadata");
        }
        if(result.size()!=requested.size())throw new IllegalArgumentException("missing configured metadata");
        return Map.copyOf(result);
    }
    private static BigDecimal decimal(JsonNode value){String s=text(value);if(s.length()>48||!s.matches("[0-9]+(?:\\.[0-9]+)?"))throw new IllegalArgumentException("metadata decimal");return new BigDecimal(s);}
    private static String text(JsonNode value){if(!value.isTextual())throw new IllegalArgumentException("decimal string required");return value.textValue();}
    private static long id(JsonNode root,String key){var n=root.path(key); if(!n.isIntegralNumber()||!n.canConvertToLong())throw new IllegalArgumentException("invalid "+key);return n.longValue();}
    private static List<Level> levels(JsonNode values,InstrumentMetadata metadata) {
        if(!values.isArray()||values.size()>20000)throw new IllegalArgumentException("depth array bound");
        var levels=new ArrayList<Level>(values.size());
        for(var level:values) { if(!level.isArray()||level.size()!=2)throw new IllegalArgumentException("depth level pair");
            levels.add(new Level(metadata.price(text(level.get(0))),metadata.quantity(text(level.get(1))))); }
        return List.copyOf(levels);
    }
}
