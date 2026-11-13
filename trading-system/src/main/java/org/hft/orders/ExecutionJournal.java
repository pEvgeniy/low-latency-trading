package org.hft.orders;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/** In-memory, ordered application journal: accepted commands, unique reports and local recovery decisions. */
public final class ExecutionJournal {
    public sealed interface Entry permits OrderCommand, OrderReport, Connection, Reconciliation, OrderUpdate, Halt, Resume, LocalNotSent { }
    /** Trusted proof that an outstanding local command never reached the transport. IDs remain consumed. */
    public record LocalNotSent(String requestId) implements Entry {
        public LocalNotSent { OrderValidation.identifier(requestId); }
    }
    public record Connection(boolean connected) implements Entry { }
    /** Protocol failure or unsupported event: freeze processing until explicit authority and resume. */
    public record Halt(String reason) implements Entry {
        public Halt { Objects.requireNonNull(reason); }
    }
    public record Resume() implements Entry { }

    /**
     * Explicit trusted application snapshot, NOT a FIX wire message or an inferred cancel.
     * Authority confirms a stable version and absence of outstanding requests at this ordered boundary.
     */
    public record Reconciliation(String rootId, String acceptedClOrdId, String exchangeOrderId,
                                 OwnOrder.Status status, long orderQty, long cumQty, long leavesQty,
                                 BigDecimal price, boolean executionCorrection) implements Entry {
        public Reconciliation(String rootId, String acceptedClOrdId, String exchangeOrderId, OwnOrder.Status status,
                              long orderQty, long cumQty, long leavesQty, BigDecimal price) {
            this(rootId, acceptedClOrdId, exchangeOrderId, status, orderQty, cumQty, leavesQty, price, false);
        }
        public Reconciliation {
            OrderValidation.identifier(rootId); OrderValidation.identifier(acceptedClOrdId); OrderValidation.identifier(exchangeOrderId);
            Objects.requireNonNull(status); price = OrderValidation.positivePrice(price);
        }
    }

    // Immutable prefix nodes may be shared by isolated transaction candidates. Only this handle changes.
    private record Node(Entry entry, Node previous) { }
    private Node tail;
    private int size;

    public ExecutionJournal() { }

    private ExecutionJournal(Node tail, int size) {
        this.tail = tail;
        this.size = size;
    }

    /** Owner-only O(1) fork; appends on either branch cannot change the other's prefix. */
    ExecutionJournal copy() { return new ExecutionJournal(tail, size); }

    void append(Entry entry) {
        int nextSize = Math.incrementExact(size);
        var next = new Node(Objects.requireNonNull(entry), tail);
        tail = next;
        size = nextSize;
    }

    int size() { return size; }

    /** Detached chronological snapshot. Materialization remains O(n), outside candidate copying. */
    public List<Entry> entries() {
        var snapshot = new Entry[size];
        var node = tail;
        for (int i = size - 1; i >= 0; i--) {
            snapshot[i] = node.entry();
            node = node.previous();
        }
        return List.of(snapshot);
    }

    public static OrderLifecycleTracker replay(List<Entry> entries) {
        var tracker = new OrderLifecycleTracker();
        for (var entry : List.copyOf(entries)) tracker.on(entry);
        return tracker;
    }
}
