package org.hft.marketdata.binance;

import org.hft.engine.NettyConfiguration;
import org.junit.jupiter.api.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class BinanceDepthDecoderTest {
    final NettyConfiguration c=NettyConfiguration.load(new String[0]);
    final FixtureReplay fixture=new FixtureReplay(c);
    final BinanceDepthDecoder decoder=new BinanceDepthDecoder(c.maxFrameBytes());
    BinanceDepthDecoderTest()throws Exception{}
    @Test void combinedStreamAndSnapshotUseSameExactMetadata(){
        var metadata=decoder.metadata(fixture.metadata(),c.symbols());assertEquals(3,metadata.size());
        for(String symbol:c.symbols()){
            var u=decoder.update(fixture.bytes(symbol,"initial"),metadata,123);
            assertEquals(symbol,u.symbol());assertEquals(100,u.first());assertEquals(101,u.last());assertEquals(123,u.receivedNanos());assertEquals(1700000000101L,u.exchangeMillis());
            var snapshot=decoder.snapshot(fixture.bytes(symbol,"snapshot"),metadata.get(symbol));
            assertEquals(2*snapshot.bids().getFirst().quantity(),u.bids().getFirst().quantity());assertEquals(100,snapshot.last());
        }
        assertNotEquals(metadata.get("BTCUSDT").tickSize(),metadata.get("ETHUSDT").tickSize());
    }
    @Test void mismatchUnknownAndInvalidJsonAreIdentified(){
        var metadata=decoder.metadata(fixture.metadata(),c.symbols());String base=new String(fixture.bytes("BTCUSDT","initial"),StandardCharsets.UTF_8);
        var mismatch=base.replace("btcusdt@depth@100ms","ethusdt@depth@100ms");
        assertEquals("BTCUSDT",assertThrows(BinanceDepthDecoder.Invalid.class,()->decoder.update(mismatch.getBytes(StandardCharsets.UTF_8),metadata,0)).symbol());
        var unknown=base.replace("BTCUSDT","OTHER").replace("btcusdt","other");
        assertEquals("OTHER",assertThrows(BinanceDepthDecoder.Invalid.class,()->decoder.update(unknown.getBytes(StandardCharsets.UTF_8),metadata,0)).symbol());
        for(String invalid:List.of("{", "[]",base+" {}","{\"e\":1,\"e\":2}"))assertThrows(BinanceDepthDecoder.Invalid.class,()->decoder.update(invalid.getBytes(StandardCharsets.UTF_8),metadata,0));
    }
    @Test void missingMetadataAndPayloadBoundsFail(){
        assertThrows(IllegalArgumentException.class,()->decoder.metadata(fixture.metadata(),List.of("UNKNOWN")));
        assertThrows(BinanceDepthDecoder.Invalid.class,()->new BinanceDepthDecoder(128).update(fixture.bytes("BTCUSDT","initial"),Map.of(),0));
    }
    @Test void invalidIntervalsAndDecimalPrecisionFail(){
        var m=decoder.metadata(fixture.metadata(),c.symbols());String raw=new String(fixture.bytes("BTCUSDT","initial"),StandardCharsets.UTF_8);
        for(String modified:List.of(raw.replace("\"U\":100","\"U\":102"),raw.replace("100.00","100.001"),raw.replace("0.00200","-0.00200")))
            assertThrows(IllegalArgumentException.class,()->decoder.update(modified.getBytes(StandardCharsets.UTF_8),m,0));
    }
}
