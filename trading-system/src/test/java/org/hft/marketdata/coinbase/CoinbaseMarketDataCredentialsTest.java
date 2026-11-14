package org.hft.marketdata.coinbase;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

class CoinbaseMarketDataCredentialsTest {
    Map<String,String> env(){byte[] secret=new byte[64];for(int i=0;i<64;i++)secret[i]=(byte)i;
        return Map.of("COINBASE_EXCHANGE_KEY","fake-test-key","COINBASE_EXCHANGE_PASSPHRASE","fake-passphrase","COINBASE_EXCHANGE_SECRET",Base64.getEncoder().encodeToString(secret));}
    @Test void exchangeHmacMatchesIndependentReferenceAndContainsOnlyMarketChannels()throws Exception{
        var credentials=CoinbaseMarketDataCredentials.test(env(),()->1700000000L);var json=new ObjectMapper().readTree(credentials.subscription(List.of("BTC-USD","ETH-USD")));
        assertEquals("4w5N81jN+R8BEl+8gu26Lel0jalXF5uTezix+T8v9eY=",json.path("signature").asText());
        assertEquals("subscribe",json.path("type").asText());assertEquals("full",json.path("channels").get(0).asText());assertEquals("heartbeat",json.path("channels").get(1).asText());
        assertFalse(json.has("secret"));assertFalse(credentials.toString().contains("fake"));
    }
    @Test void reconnectUsesFreshTimestampAndSignature()throws Exception{
        var time=new AtomicLong(1700000000L);var credentials=CoinbaseMarketDataCredentials.test(env(),time::get);var a=credentials.subscription(List.of("BTC-USD"));time.incrementAndGet();assertNotEquals(a,credentials.subscription(List.of("BTC-USD")));
    }
    @Test void missingAndInvalidCredentialsNeverEchoSecrets(){
        assertThrows(IllegalArgumentException.class,()->CoinbaseMarketDataCredentials.test(Map.of(),()->0));
        var values=new HashMap<>(env());values.put("COINBASE_EXCHANGE_SECRET","secret-not-base64");var error=assertThrows(IllegalArgumentException.class,()->CoinbaseMarketDataCredentials.test(values,()->0));assertFalse(error.getMessage().contains("secret-not-base64"));
    }
}
