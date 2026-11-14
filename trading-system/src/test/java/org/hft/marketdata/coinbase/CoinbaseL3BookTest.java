package org.hft.marketdata.coinbase;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.hft.marketdata.InstrumentMetadata;
import org.junit.jupiter.api.*;
import java.math.BigDecimal;
import static org.junit.jupiter.api.Assertions.*;

class CoinbaseL3BookTest {
    final ObjectMapper json=new ObjectMapper();
    final String bid="00000000-0000-0000-0000-000000000001",ask="00000000-0000-0000-0000-000000000002";
    CoinbaseL3Book book(){var b=new CoinbaseL3Book(new InstrumentMetadata("BTC-USD",new BigDecimal("0.01"),new BigDecimal("0.01")),3);b.add(bid,"buy","100","1");b.add(ask,"sell","101","1");return b;}
    void apply(CoinbaseL3Book b,String text)throws Exception{b.apply(json.readTree(text));}
    @Test void receivedDoesNotAddAndUnknownDoneChangeDoNotMutateRestingBook()throws Exception{
        var b=book();var before=b.checksum();String id="00000000-0000-0000-0000-000000000003";
        apply(b,"{\"type\":\"received\"}");apply(b,"{\"type\":\"done\",\"order_id\":\""+id+"\"}");apply(b,"{\"type\":\"change\",\"order_id\":\""+id+"\"}");assertEquals(before,b.checksum());
    }
    @Test void makerMatchDecrementsOnlySpecifiedRestingOrder()throws Exception{
        var b=book();apply(b,"{\"type\":\"match\",\"maker_order_id\":\""+ask+"\",\"price\":\"101\",\"size\":\"0.4\"}");assertEquals(60,b.levels(2).asks().getFirst().quantity());assertEquals(100,b.levels(2).bids().getFirst().quantity());
    }
    @Test void changeSizeAndPriceUseExistingBookInvariants()throws Exception{
        var b=book();apply(b,"{\"type\":\"change\",\"order_id\":\""+bid+"\",\"old_size\":\"1\",\"new_size\":\"0.5\",\"new_price\":\"99\"}");assertEquals(9900,b.levels(2).bids().getFirst().priceTicks());assertEquals(50,b.levels(2).bids().getFirst().quantity());
    }
    @Test void invalidMatchAndDuplicateOpenAreAtomic()throws Exception{
        var b=book();var before=b.checksum();assertThrows(IllegalArgumentException.class,()->apply(b,"{\"type\":\"match\",\"maker_order_id\":\""+ask+"\",\"price\":\"101\",\"size\":\"2\"}"));
        assertThrows(IllegalArgumentException.class,()->b.add(bid,"buy","100","1"));assertEquals(before,b.checksum());
    }
    @Test void doneAfterFullMatchIsAnExpectedNoOp()throws Exception{
        var b=book();apply(b,"{\"type\":\"match\",\"maker_order_id\":\""+ask+"\",\"price\":\"101\",\"size\":\"1\"}");apply(b,"{\"type\":\"done\",\"order_id\":\""+ask+"\"}");assertEquals(1,b.size());
    }
}
