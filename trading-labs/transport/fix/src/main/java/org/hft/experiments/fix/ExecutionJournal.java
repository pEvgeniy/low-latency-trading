package org.hft.experiments.fix;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** In-memory, ordered application journal: accepted commands, unique reports and local recovery decisions. */
public final class ExecutionJournal {
    public sealed interface Entry permits OrderCommand, FixMessage, Connection, Reconciliation { }
    public record Connection(boolean connected) implements Entry { }

    /**
     * Explicit trusted application snapshot, NOT a FIX wire message or an inferred cancel.
     * Authority confirms a stable version and absence of outstanding requests at this ordered boundary.
     */
    public record Reconciliation(String rootId, String acceptedClOrdId, String exchangeOrderId,
                                 OwnOrder.Status status, long orderQty, long cumQty, long leavesQty,
                                 BigDecimal price) implements Entry {
        public Reconciliation {
            OwnOrder.id(rootId); OwnOrder.id(acceptedClOrdId); OwnOrder.id(exchangeOrderId);
            Objects.requireNonNull(status); price = OwnOrder.positivePrice(price);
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
