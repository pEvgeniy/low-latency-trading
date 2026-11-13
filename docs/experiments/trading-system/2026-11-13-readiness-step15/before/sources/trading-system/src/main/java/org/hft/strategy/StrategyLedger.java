package org.hft.strategy;

import org.hft.orders.OrderUpdate;
import org.hft.orders.OwnOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Single-owner accounting: prepare a fill before risk; retain isolated copies for market/recovery batches. */
final class StrategyLedger {
    final Map<String, OrderUpdate> fills = new HashMap<>();
    final List<OrderUpdate> awaitingMarkout = new ArrayList<>();
    private record Totals(long cash, long position, long mid, long buy, long sell, long negative) { }
    private Totals totals;

    StrategyLedger() { this(new Totals(0, 0, 0, 0, 0, 0)); }
    private StrategyLedger(Totals totals) { this.totals = totals; }

    /** The immutable before reference validates freshness without a wrapping version counter. */
    static final class PreparedFill {
        private final StrategyLedger owner;
        private final Totals before, after;
        private final OrderUpdate event;
        private PreparedFill(StrategyLedger owner, Totals before, Totals after, OrderUpdate event) {
            this.owner = owner; this.before = before; this.after = after; this.event = event;
        }
        long position() { return after.position(); }
    }

    long position() { return totals.position(); }

    StrategyLedger copy() {
        var c = new StrategyLedger(totals); c.fills.putAll(fills); c.awaitingMarkout.addAll(awaitingMarkout);
        return c;
    }
    /** Null means exact duplicate. All arithmetic is checked before either history or totals change. */
    PreparedFill prepareFill(OrderUpdate event) {
        var old = fills.get(event.eventId());
        if (old != null) {
            if (!old.equals(event)) throw new IllegalArgumentException("conflicting execution replay");
            return null;
        }
        if (event.kind() != OrderUpdate.Kind.FILL || event.quantity() <= 0) throw new IllegalArgumentException("confirmed fill required");
        long price = Math.multiplyExact(event.price().longValueExact(), 2);
        long value = Math.multiplyExact(price, event.quantity());
        boolean buying = event.side() == OwnOrder.Side.BUY;
        long cash = buying ? Math.subtractExact(totals.cash(), value) : Math.addExact(totals.cash(), value);
        long position = buying ? Math.addExact(totals.position(), event.quantity()) : Math.subtractExact(totals.position(), event.quantity());
        long buy = buying ? Math.addExact(totals.buy(), event.quantity()) : totals.buy();
        long sell = buying ? totals.sell() : Math.addExact(totals.sell(), event.quantity());
        Math.addExact(cash, Math.multiplyExact(position, totals.mid()));
        return new PreparedFill(this, totals, new Totals(cash, position, totals.mid(), buy, sell, totals.negative()), event);
    }
    /** Publish only after risk accepted the event and position agrees. Owner-only; VM failures excluded. */
    void commitFill(PreparedFill fill) {
        Objects.requireNonNull(fill);
        if (fill.owner != this) throw new IllegalArgumentException("foreign prepared fill");
        if (fill.before != totals) throw new IllegalStateException("stale prepared fill");
        fills.put(fill.event.eventId(), fill.event); awaitingMarkout.add(fill.event);
        totals = fill.after;
    }
    boolean fill(OrderUpdate event) {
        var prepared = prepareFill(event);
        if (prepared == null) return false;
        commitFill(prepared); return true;
    }
    void market(long nextMid) {
        Math.addExact(totals.cash(), Math.multiplyExact(totals.position(), nextMid));
        long negative = totals.negative();
        for (var f : awaitingMarkout) {
            long fillHalf = Math.multiplyExact(f.price().longValueExact(), 2);
            boolean adverse = f.side() == OwnOrder.Side.BUY ? nextMid < fillHalf : nextMid > fillHalf;
            if (adverse) negative = Math.incrementExact(negative);
        }
        var next = new Totals(totals.cash(), totals.position(), nextMid, totals.buy(), totals.sell(), negative);
        awaitingMarkout.clear(); totals = next;
    }
    StrategySnapshot snapshot(long updates, long rejects, long cancels) {
        return new StrategySnapshot(totals.cash(), totals.position(), totals.mid(), Math.addExact(totals.cash(), Math.multiplyExact(totals.position(), totals.mid())),
                totals.buy(), totals.sell(), fills.size(), updates, rejects, cancels, totals.negative());
    }
}
