package org.hft.experiments.matching;

/** Intrusive FIFO owned by MatchingEngine. ID index addresses nodes directly, never scans the FIFO. */
final class PriceLevel {
    static final class Node {
        final long id;
        final String participant, root;
        final MatchingOrder.Side side;
        String client;
        long price, total, cum, remaining, priority;
        Node previous, next;
        PriceLevel level;
        Node(MatchingOrder order) {
            id = order.orderId(); participant = order.participant(); root = order.rootRequestId(); client = order.clientRequestId();
            side = order.side(); price = order.priceTicks(); total = order.totalQuantity(); cum = order.cumQuantity();
            remaining = order.remainingQuantity(); priority = order.priority();
        }
        MatchingOrder snapshot() { return new MatchingOrder(id, participant, root, client, side, price, total, cum, remaining, priority); }
    }
    final MatchingOrder.Side side;
    final long price;
    Node head, tail;
    long total;
    PriceLevel(MatchingOrder.Side side, long price) { this.side = side; this.price = price; }
    void append(Node node) {
        long nextTotal = Math.addExact(total, node.remaining);
        node.level = this; node.previous = tail; node.next = null;
        if (tail == null) head = node; else tail.next = node;
        tail = node; total = nextTotal;
    }
    /** Caller accounts for quantity BEFORE unlinking (fill or explicit removal). */
    void unlink(Node node) {
        if (node.previous == null) head = node.next; else node.previous.next = node.next;
        if (node.next == null) tail = node.previous; else node.next.previous = node.previous;
        node.previous = node.next = null; node.level = null;
    }
}
