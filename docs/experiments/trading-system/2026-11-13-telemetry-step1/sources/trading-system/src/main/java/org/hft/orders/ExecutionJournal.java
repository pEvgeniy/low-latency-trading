package org.hft.orders;

import java.math.BigDecimal;
import java.util.ArrayList;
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

    private final List<Entry> entries = new ArrayList<>();
    void append(Entry entry) { entries.add(entry); }
    int size() { return entries.size(); }
    public List<Entry> entries() { return List.copyOf(entries); }

    public static OrderLifecycleTracker replay(List<Entry> entries) {
        var tracker = new OrderLifecycleTracker();
        for (var entry : List.copyOf(entries)) tracker.on(entry);
        return tracker;
    }
}
