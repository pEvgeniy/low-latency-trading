package org.hft.experiments.strategy;

import org.hft.experiments.fix.OrderUpdate;
import org.hft.experiments.fix.OwnOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Candidate copies allow checked accounting BEFORE the existing tracker/risk accepts an execution. */
final class StrategyLedger {
    final Map<String, OrderUpdate> fills = new HashMap<>();
    final List<OrderUpdate> awaitingMarkout = new ArrayList<>();
    long cash, position, mid, buy, sell, negative;
    StrategyLedger copy() {
        var c = new StrategyLedger(); c.fills.putAll(fills); c.awaitingMarkout.addAll(awaitingMarkout);
        c.cash = cash; c.position = position; c.mid = mid; c.buy = buy; c.sell = sell; c.negative = negative; return c;
    }
    boolean fill(OrderUpdate event) {
        var old = fills.get(event.eventId());
        if (old != null) {
            if (!old.equals(event)) throw new IllegalArgumentException("conflicting execution replay");
            return false;
        }
        if (event.kind() != OrderUpdate.Kind.FILL || event.quantity() <= 0) throw new IllegalArgumentException("confirmed fill required");
        long price = Math.multiplyExact(event.price().longValueExact(), 2);
        long value = Math.multiplyExact(price, event.quantity());
        boolean buying = event.side() == OwnOrder.Side.BUY;
        cash = buying ? Math.subtractExact(cash, value) : Math.addExact(cash, value);
        position = buying ? Math.addExact(position, event.quantity()) : Math.subtractExact(position, event.quantity());
        if (buying) buy = Math.addExact(buy, event.quantity()); else sell = Math.addExact(sell, event.quantity());
        Math.addExact(cash, Math.multiplyExact(position, mid));
        fills.put(event.eventId(), event); awaitingMarkout.add(event); return true;
    }
    void market(long nextMid) {
        Math.addExact(cash, Math.multiplyExact(position, nextMid));
        for (var f : awaitingMarkout) {
            long fillHalf = Math.multiplyExact(f.price().longValueExact(), 2);
            boolean adverse = f.side() == OwnOrder.Side.BUY ? nextMid < fillHalf : nextMid > fillHalf;
            if (adverse) negative = Math.incrementExact(negative);
        }
        awaitingMarkout.clear(); mid = nextMid;
    }
    StrategySnapshot snapshot(long updates, long rejects, long cancels) {
        return new StrategySnapshot(cash, position, mid, Math.addExact(cash, Math.multiplyExact(position, mid)),
                buy, sell, fills.size(), updates, rejects, cancels, negative);
    }
}
