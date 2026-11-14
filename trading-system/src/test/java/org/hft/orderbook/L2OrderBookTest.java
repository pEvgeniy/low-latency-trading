package org.hft.orderbook;

import org.hft.marketdata.InstrumentMetadata;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class L2OrderBookTest {
    private static L2OrderBook.Level l(long p,long q){return new L2OrderBook.Level(p,q);}
    @Test void quantitiesReplaceAndZeroDeletesWithBestFirstLevels(){
        var b=new L2OrderBook(5);b.snapshot(List.of(l(99,5),l(100,6)),List.of(l(103,7),l(102,8)));
        b.update(List.of(l(100,9),l(99,0)),List.of(l(102,0)));
        assertEquals(List.of(l(100,9)),b.view().bids());assertEquals(List.of(l(103,7)),b.view().asks());
        assertEquals(100,b.bestBid().orElseThrow());assertEquals(103,b.bestAsk().orElseThrow());
    }
    @Test void invalidCrossedOrCapacityUpdateIsAtomicAcrossSides(){
        var b=new L2OrderBook(2);b.snapshot(List.of(l(99,5)),List.of(l(102,8)));var before=b.view();
        assertThrows(IllegalArgumentException.class,()->b.update(List.of(l(100,5)),List.of(l(100,8))));assertEquals(before,b.view());
        assertThrows(IllegalStateException.class,()->b.update(List.of(l(98,1),l(97,1)),List.of(l(103,8))));assertEquals(before,b.view());
        assertThrows(IllegalArgumentException.class,()->b.update(List.of(l(99,1),l(99,2)),List.of()));assertEquals(before,b.view());
    }
    @Test void midpointOverflowRejectsBeforePublication(){
        var b=new L2OrderBook(2);b.snapshot(List.of(l(1,1)),List.of(l(2,1)));var before=b.view();
        assertThrows(ArithmeticException.class,()->b.snapshot(List.of(l(Long.MAX_VALUE-1,1)),List.of(l(Long.MAX_VALUE,1))));assertEquals(before,b.view());
    }
    @Test void snapshotAndQueriesAreDetached(){
        var b=new L2OrderBook(2);b.snapshot(List.of(l(1,1)),List.of());var before=b.view();b.update(List.of(l(1,2)),List.of());
        assertEquals(List.of(l(1,1)),before.bids());assertThrows(UnsupportedOperationException.class,()->before.bids().clear());assertTrue(b.bestAsk().isEmpty());
    }
    @Test void exactInstrumentSpecificDecimalUnitsAndHalfTickMid(){
        var m=new InstrumentMetadata("BTCUSDT",new BigDecimal("0.01"),new BigDecimal("0.00001"));
        assertEquals(12345,m.price("123.450000"));assertEquals(123,m.quantity("0.00123"));assertEquals(0,m.quantity("0.00000"));
        assertEquals("123.455",m.midText(12345,12346));assertEquals("0.00123",m.quantityText(123));
        var other=new InstrumentMetadata("ETHUSDT",new BigDecimal("0.25"),new BigDecimal("0.1"));assertEquals(5,other.price("1.25"));
    }
    @Test void invalidPrecisionNegativeZeroPriceAndOverflowAreRejected(){
        var m=new InstrumentMetadata("BTCUSDT",new BigDecimal("0.01"),new BigDecimal("0.001"));
        for(String text:List.of("-1","0","NaN","1e3","1.001","9223372036854775808"))assertThrows(RuntimeException.class,()->m.price(text),text);
        assertThrows(ArithmeticException.class,()->m.quantity("0.0001"));assertThrows(IllegalArgumentException.class,()->m.quantity("-0.1"));
        assertThrows(IllegalArgumentException.class,()->new L2OrderBook.Level(1,-1));
    }
}
