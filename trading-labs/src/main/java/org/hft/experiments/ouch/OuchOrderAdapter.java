package org.hft.experiments.ouch;

import org.hft.experiments.fix.ExecutionJournal;
import org.hft.experiments.fix.OrderCommand;
import org.hft.experiments.fix.OrderLifecycleTracker;
import org.hft.experiments.fix.OrderUpdate;
import org.hft.experiments.fix.OwnOrder;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;

import static org.hft.experiments.ouch.OuchWire.limitPrice;
import static org.hft.experiments.ouch.OuchWire.price;
import static org.hft.experiments.ouch.OuchWire.reference;
import static org.hft.experiments.ouch.OuchWire.require;

/**
 * One account/day, one owner. Synthetic deliverySequence represents the guaranteed ordered outbound
 * stream supplied by a future transport, not an OUCH wire field. It disambiguates incremental C events.
 * Own-order business state and normalized replay remain in the EXISTING tracker/journal.
 */
public final class OuchOrderAdapter {
    private record Ref(String root, String clientId) {
    }

    private record Sent(String root, Ouch50Encoder.Request request, ByteBuffer wire) {
    }

    private record FillKey(long ref, long match) {
    }

    private final Ouch50Encoder encoder = new Ouch50Encoder();
    private final Ouch50Decoder decoder = new Ouch50Decoder();
    private final OrderLifecycleTracker tracker = new OrderLifecycleTracker();
    private final Map<Long, Ref> references = new HashMap<>();
    private final Map<String, Sent> sent = new HashMap<>();
    private final Map<Long, Ouch50Decoder.Message> deliveries = new HashMap<>();
    private final Map<FillKey, Ouch50Decoder.Executed> fills = new HashMap<>();
    private long highestRef;
    private long nextDelivery = 1;

    public OrderLifecycleTracker tracker() {
        return tracker;
    }

    public long nextDeliverySequence() {
        return nextDelivery;
    }

    public ByteBuffer enter(long ref, OrderCommand.New command) {
        return enter(ref, command, 'N');
    }

    public ByteBuffer enter(long ref, OrderCommand.New command, char crossType) {
        newRef(ref);
        var request = new Ouch50Encoder.Enter(ref, command.side() == OwnOrder.Side.BUY ? 'B' : 'S',
                command.quantity(), command.symbol(), limitPrice(command.price()), '0', 'Y', 'P', 'N', crossType, command.requestId());
        var wire = encoder.encode(request); // All wire validation before registering any exposure.
        tracker.on(command);
        references.put(ref, new Ref(command.requestId(), command.requestId()));
        highestRef = ref;
        sent.put(command.requestId(), new Sent(command.requestId(), request, wire));
        return wire.asReadOnlyBuffer();
    }

    public ByteBuffer replace(long oldRef, long newRef, OrderCommand.Replace command) {
        newRef(newRef);
        var ref = current(oldRef);
        require(ref.root().equals(command.rootId()), "replacement root mismatch");
        var request = new Ouch50Encoder.Replace(oldRef, newRef, command.quantity(), limitPrice(command.price()),
                '0', 'Y', 'N', command.requestId());
        var wire = encoder.encode(request);
        tracker.on(command);
        references.put(newRef, new Ref(ref.root(), command.requestId()));
        highestRef = newRef;
        sent.put(command.requestId(), new Sent(ref.root(), request, wire));
        return wire.asReadOnlyBuffer();
    }

    /**
     * X quantity is intended TOTAL size, not a decrement. Zero requests the entire open balance.
     */
    public ByteBuffer cancel(long refNum, String requestId, long intendedTotal) {
        var ref = current(refNum);
        var order = tracker.order(ref.root());
        require(intendedTotal == 0 || intendedTotal < order.orderQty(), "cancel must reduce liability");
        var request = new Ouch50Encoder.Cancel(refNum, intendedTotal);
        var wire = encoder.encode(request);
        tracker.on(new OrderCommand.Cancel(requestId, ref.root()));
        sent.put(requestId, new Sent(ref.root(), request, wire));
        return wire.asReadOnlyBuffer();
    }

    /**
     * Safe benign retransmission of exact original bytes, including after reconnect before A.
     * It does not create another command, ID, pending action or exposure in the tracker.
     */
    public ByteBuffer retransmit(String requestId) {
        var original = sent.get(requestId);
        require(original != null && tracker.view().connected() && !tracker.view().halted(), "cannot retransmit");
        var pending = tracker.order(original.root()).pending().orElseThrow(() -> new IllegalArgumentException("request resolved"));
        require(pending.requestId().equals(requestId), "not the outstanding request");
        return original.wire().asReadOnlyBuffer();
    }

    /**
     * Protocol/domain errors halt further processing and all new commands; quantities remain last known.
     */
    public boolean receive(long deliverySequence, ByteBuffer bytes) {
        require(!tracker.view().halted(), "OUCH processing halted");
        try {
            var message = decoder.decode(bytes);
            require(deliverySequence > 0 && deliverySequence < Long.MAX_VALUE, "delivery sequence range");
            var old = deliveries.get(deliverySequence);
            if (old != null) {
                require(old.equals(message), "conflicting delivery replay");
                return false;
            }
            require(deliverySequence == nextDelivery, "missing/unknown delivery sequence: reconciliation required");
            if (message instanceof Ouch50Decoder.BrokenTrade) {
                throw new IllegalArgumentException("Broken Trade requires authoritative execution correction");
            }
            if (message instanceof Ouch50Decoder.Executed execution) {
                var previous = fills.get(new FillKey(execution.userRefNum(), execution.matchNumber()));
                if (previous != null) {
                    require(previous.equals(execution), "conflicting execution match");
                    deliveries.put(deliverySequence, message);
                    nextDelivery++;
                    return false;
                }
            }
            var update = normalize(deliverySequence, message);
            boolean applied = tracker.on(update);
            deliveries.put(deliverySequence, message);
            if (message instanceof Ouch50Decoder.Executed execution) {
                fills.put(new FillKey(execution.userRefNum(), execution.matchNumber()), execution);
            }
            nextDelivery++;
            return applied;
        } catch (RuntimeException failure) {
            tracker.on(new ExecutionJournal.Halt("OUCH: " + failure.getMessage()));
            throw failure;
        }
    }

    public void connection(boolean connected) {
        tracker.on(new ExecutionJournal.Connection(connected));
    }

    /**
     * Authority also supplies the next guaranteed stream position; no automatic skipping/resend engine.
     */
    public void resumeAfterReconciliation(long nextSequence) {
        require(nextSequence >= nextDelivery && nextSequence < Long.MAX_VALUE, "authority delivery cutoff");
        tracker.on(new ExecutionJournal.Resume());
        nextDelivery = nextSequence;
    }

    private OrderUpdate normalize(long sequence, Ouch50Decoder.Message message) {
        var ref = references.get(message.userRefNum());
        require(ref != null, "unknown UserRefNum");
        var order = tracker.order(ref.root());
        String client = ref.clientId(), orig = "", exchange = order.exchangeOrderId();
        String eventId = "OUCH/event/" + sequence;
        var kind = OrderUpdate.Kind.REJECTED;
        long quantity = 0;
        BigDecimal price = BigDecimal.ZERO;
        boolean dead = false;
        switch (message) {
            case Ouch50Decoder.Acknowledged a -> {
                var t = a.terms();
                require(t.side() == (order.side() == OwnOrder.Side.BUY ? 'B' : 'S')
                                && t.symbol().stripTrailing().equals(order.symbol()) && t.clOrdId().stripTrailing().equals(client),
                        "acknowledgement identity/side/symbol mismatch");
                require(t.timeInForce() == '0' && t.capacity() == 'P' && t.sweep() == 'N', "unsupported accepted instructions");
                var initial = (Ouch50Encoder.Enter) sent.get(order.rootId()).request();
                require(t.crossType() == initial.crossType(), "accepted cross type mismatch");
                require(t.orderReference() != 0, "zero exchange order reference");
                price = price(t.price());
                limitPrice(price);
                exchange = Long.toUnsignedString(t.orderReference());
                quantity = t.quantity();
                dead = t.state() == 'D';
                if (a.type() == 'A') {
                    require(sent.get(client).request() instanceof Ouch50Encoder.Enter, "A for replacement ref");
                    kind = OrderUpdate.Kind.ACCEPTED;
                } else {
                    var oldRef = current(a.origUserRefNum());
                    require(oldRef.root().equals(ref.root()), "replacement chain mismatch");
                    var request = (Ouch50Encoder.Replace) sent.get(client).request();
                    require(request.origUserRefNum() == a.origUserRefNum(), "wrong OrigUserRefNum");
                    orig = oldRef.clientId();
                    kind = OrderUpdate.Kind.REPLACED;
                }
            }
            case Ouch50Decoder.Executed e -> {
                current(e.userRefNum());
                kind = OrderUpdate.Kind.FILL;
                quantity = e.quantity();
                price = price(e.price());
                limitPrice(price);
                eventId = "OUCH/fill/" + e.userRefNum() + "/" + Long.toUnsignedString(e.matchNumber());
            }
            case Ouch50Decoder.Canceled c -> {
                current(c.userRefNum());
                kind = OrderUpdate.Kind.REDUCED;
                quantity = c.decrement();
            }
            case Ouch50Decoder.Rejected j -> {
                require(j.clOrdId().stripTrailing().equals(client), "rejection ClOrdID mismatch");
                kind = OrderUpdate.Kind.REJECTED;
            }
            case Ouch50Decoder.CancelPending p -> {
                current(p.userRefNum());
                var pending = order.pending().orElseThrow();
                var request = (Ouch50Encoder.Cancel) sent.get(pending.requestId()).request();
                require(request.intendedTotalQuantity() == 0 && isCross(order.rootId()), "P only for full cross cancel");
                kind = OrderUpdate.Kind.CANCEL_PENDING;
                client = pending.requestId();
                orig = order.acceptedClOrdId();
            }
            case Ouch50Decoder.CancelReject i -> {
                current(i.userRefNum());
                var pending = order.pending().orElseThrow();
                var request = (Ouch50Encoder.Cancel) sent.get(pending.requestId()).request();
                require(request.intendedTotalQuantity() > 0 && isCross(order.rootId()), "I only for partial cross cancel");
                kind = OrderUpdate.Kind.CANCEL_REJECTED;
                client = pending.requestId();
                orig = order.acceptedClOrdId();
            }
            case Ouch50Decoder.BrokenTrade ignored -> throw new AssertionError();
        }
        return new OrderUpdate(eventId, kind, client, orig, exchange, order.symbol(), order.side(), quantity, price, dead);
    }

    private boolean isCross(String root) {
        char cross = ((Ouch50Encoder.Enter) sent.get(root).request()).crossType();
        return cross == 'O' || cross == 'C' || cross == 'H';
    }

    private Ref current(long value) {
        var ref = references.get(value);
        require(ref != null && tracker.order(ref.root()).acceptedClOrdId().equals(ref.clientId()), "unknown/stale order reference");
        return ref;
    }

    private void newRef(long value) {
        reference(value);
        require(value > highestRef && !references.containsKey(value), "UserRefNum reused/non-increasing");
    }
}
