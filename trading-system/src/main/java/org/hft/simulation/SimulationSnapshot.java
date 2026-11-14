package org.hft.simulation;

import org.hft.gateway.GatewayStatus;
import org.hft.matching.MatchingEvent;
import org.hft.orderbook.BookSnapshot;
import org.hft.orderbook.L2Projection;
import org.hft.orders.ExecutionJournal;
import org.hft.orders.OwnOrder;
import org.hft.risk.RiskSnapshot;
import org.hft.strategy.StrategySnapshot;

import java.util.List;
import java.util.Map;
import java.util.Optional;

public record SimulationSnapshot(SimulationConfiguration configuration,
                                 List<DeterministicFaultInjector.Rule> faultRules,
                                 List<MatchingEvent.Traded> trades, BookSnapshot authoritative,
                                 BookSnapshot reconstructed,
                                 L2Projection.Snapshot l2, List<OwnOrder> ownOrders,
                                 List<ExecutionJournal.Entry> journal,
                                 Optional<org.hft.strategy.MarketSnapshot> finalMarket,
                                 StrategySnapshot accounting, ReferenceAccountingLedger.Snapshot reference,
                                 RiskSnapshot risk, GatewayStatus gateway, Map<String, Long> counters,
                                 long finalLogicalTime) {
    public SimulationSnapshot {
        faultRules = List.copyOf(faultRules);
        trades = List.copyOf(trades);
        ownOrders = List.copyOf(ownOrders);
        journal = List.copyOf(journal);
        counters = Map.copyOf(counters);
    }

    public String canonical() {
        return CanonicalSnapshotSerializer.serialize(this);
    }

    public String checksum() {
        return CanonicalSnapshotSerializer.sha256(canonical());
    }
}
