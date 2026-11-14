package org.hft.marketdata.coinbase;

import com.fasterxml.jackson.databind.JsonNode;
import org.hft.marketdata.InstrumentMetadata;
import org.hft.orderbook.*;
import java.util.*;

/** UUID translation is bounded by active public orders. Paper IDs never enter this aggregate. */
public final class CoinbaseL3Book {
    private final InstrumentMetadata metadata;
    private final int capacity;
    private final OrderBook book=new OrderBook();
    private final Map<String,Long> ids=new HashMap<>();
    private long next;
    public CoinbaseL3Book(InstrumentMetadata metadata,int capacity){this.metadata=metadata;this.capacity=capacity;}
    private static String uuid(String text){return UUID.fromString(text).toString();}
    public void add(String external,String side,String price,String size){
        String key=uuid(external);if(ids.containsKey(key)||ids.size()>=capacity)throw new IllegalArgumentException("duplicate/capacity L3 order");
        Side direction=switch(side){case "buy"->Side.BUY;case "sell"->Side.SELL;default->throw new IllegalArgumentException("side");};
        long id=Math.incrementExact(next);book.apply(new BookEvent.Add(id,direction,metadata.price(price),metadata.quantity(size)));ids.put(key,id);next=id;
    }
    public void apply(JsonNode e){
        String type=text(e,"type");
        switch(type){
            case "open"->add(text(e,"order_id"),text(e,"side"),text(e,"price"),text(e,"remaining_size"));
            case "match"->{String key=uuid(text(e,"maker_order_id"));Long id=ids.get(key);if(id==null)throw new IllegalArgumentException("unknown maker");
                var order=book.find(id).orElseThrow();if(metadata.price(text(e,"price"))!=order.priceTicks())throw new IllegalArgumentException("maker price");
                long quantity=metadata.quantity(text(e,"size"));book.apply(new BookEvent.Execute(id,quantity));if(book.find(id).isEmpty())ids.remove(key);}
            case "done"->{String key=uuid(text(e,"order_id"));Long id=ids.get(key);if(id!=null){book.apply(new BookEvent.Delete(id));ids.remove(key);}}
            case "change"->{String key=uuid(text(e,"order_id"));Long id=ids.get(key);if(id==null)return; // Received/STP market orders need not be resting.
                var old=book.find(id).orElseThrow();long qty=metadata.quantity(text(e,"new_size"));
                long price=e.hasNonNull("new_price")?metadata.price(text(e,"new_price")):old.priceTicks();
                if(e.hasNonNull("old_size")&&metadata.quantity(text(e,"old_size"))!=old.remainingQuantity())throw new IllegalArgumentException("change old size");
                if(qty==0){book.apply(new BookEvent.Delete(id));ids.remove(key);}
                else if(price==old.priceTicks()&&qty<old.remainingQuantity())book.apply(new BookEvent.CancelPartial(id,old.remainingQuantity()-qty));
                else if(price!=old.priceTicks()||qty!=old.remainingQuantity()){long replacement=Math.incrementExact(next);book.apply(new BookEvent.Replace(id,replacement,price,qty));ids.put(key,replacement);next=replacement;}}
            case "received","activate","noop"->{} // Sequence-bearing events, not resting orders.
            default->throw new IllegalArgumentException("unsupported full event: "+type);
        }
    }
    public L2OrderBook.View levels(int depth){
        var s=new L2Projection(book.snapshot(depth)).snapshot();
        return new L2OrderBook.View(s.bids().stream().map(l->new L2OrderBook.Level(l.priceTicks(),l.totalQuantity())).toList(),
                s.asks().stream().map(l->new L2OrderBook.Level(l.priceTicks(),l.totalQuantity())).toList());
    }
    /** Canonical external IDs, independent of temporary long ID allocation during recovery. */
    public String checksum(){var rows=new TreeMap<String,String>();ids.forEach((key,id)->{var o=book.find(id).orElseThrow();rows.put(key,o.side()+":"+o.priceTicks()+":"+o.remainingQuantity());});
        return org.hft.simulation.CanonicalSnapshotSerializer.sha256(rows.toString());}
    public int size(){return ids.size();}
    static String text(JsonNode n,String field){var v=n.get(field);if(v==null||!v.isTextual()||v.textValue().length()>80)throw new IllegalArgumentException("string field "+field);return v.textValue();}
}
