package org.hft.marketdata.coinbase;

import com.fasterxml.jackson.databind.ObjectMapper;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.function.LongSupplier;

/** Only signs a FULL/heartbeat WebSocket subscribe. No general REST/order signing API. */
public final class CoinbaseMarketDataCredentials {
    private final String key,passphrase;
    private final Mac hmac;
    private final LongSupplier epochSeconds;
    private final ObjectMapper json=new ObjectMapper();
    private CoinbaseMarketDataCredentials(Map<String,String> env,LongSupplier epochSeconds){
        key=required(env,"COINBASE_EXCHANGE_KEY");passphrase=required(env,"COINBASE_EXCHANGE_PASSPHRASE");
        byte[] secret=null;
        try{secret=Base64.getDecoder().decode(required(env,"COINBASE_EXCHANGE_SECRET"));
            if(secret.length!=64)throw new IllegalArgumentException("secret length");
            hmac=Mac.getInstance("HmacSHA256");hmac.init(new SecretKeySpec(secret,"HmacSHA256"));
        }catch(Exception invalid){throw new IllegalArgumentException("invalid Coinbase Exchange secret (expected base64 of 64 bytes)");}
        finally{if(secret!=null)Arrays.fill(secret,(byte)0);}
        this.epochSeconds=epochSeconds;
    }
    public static CoinbaseMarketDataCredentials environment(){return new CoinbaseMarketDataCredentials(System.getenv(),()->Instant.now().getEpochSecond());}
    static CoinbaseMarketDataCredentials test(Map<String,String> env,LongSupplier clock){return new CoinbaseMarketDataCredentials(env,clock);}
    private static String required(Map<String,String> env,String name){String v=env.get(name);if(v==null||v.isBlank()||v.length()>512)throw new IllegalArgumentException("missing/invalid environment variable "+name);return v;}
    /** Owner-only; a fresh timestamp/signature is generated on every reconnect. */
    String subscription(List<String> symbols){
        String timestamp=Long.toString(epochSeconds.getAsLong());String prehash=timestamp+"GET/users/self/verify";
        String signature=Base64.getEncoder().encodeToString(hmac.doFinal(prehash.getBytes(StandardCharsets.UTF_8)));
        var fields=new LinkedHashMap<String,Object>();fields.put("type","subscribe");fields.put("product_ids",List.copyOf(symbols));
        fields.put("channels",List.of("full","heartbeat"));fields.put("key",key);fields.put("passphrase",passphrase);fields.put("timestamp",timestamp);fields.put("signature",signature);
        try{return json.writeValueAsString(fields);}catch(Exception failure){throw new IllegalStateException("cannot encode market-data subscription");}
    }
    @Override public String toString(){return "CoinbaseMarketDataCredentials[REDACTED]";}
}
