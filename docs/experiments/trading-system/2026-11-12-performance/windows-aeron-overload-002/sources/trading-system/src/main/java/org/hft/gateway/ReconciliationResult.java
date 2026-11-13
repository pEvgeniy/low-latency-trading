package org.hft.gateway;

import org.hft.orders.ExecutionJournal;
import java.util.List;

/** Trusted ordered authority for one CURRENT reconciliation epoch; no session/reconciliation protocol. */
public record ReconciliationResult(long epoch, boolean consistent, List<ExecutionJournal.Reconciliation> orders) {
    public ReconciliationResult { orders = List.copyOf(orders); }
}
