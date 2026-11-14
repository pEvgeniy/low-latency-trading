package org.hft.engine;

import org.hft.simulation.SimulatedExchange;
import org.hft.simulation.SimulationRuntimeAdapter;
import java.util.Objects;

import org.hft.orderbook.BookSnapshot;
import org.hft.matching.MatchingOrder;
import org.hft.orders.ExecutionJournal;
import java.util.List;

/** Shutdown-only independent exchange/client accounting comparison. Never in ACTIVE hot path. */
final class EngineAudit {
    private static void same(String field, Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) throw new IllegalStateException(field + " expected=" + expected + " actual=" + actual);
    }
    record Authority(BookSnapshot book, List<MatchingOrder> own, List<SimulatedExchange.Execution> executions) {
        Authority { own = List.copyOf(own); executions = List.copyOf(executions); }
    }
    static void check(Authority authority, EngineState.Result result) {
        same("runtime L3/FIFO", authority.book(), result.book());
        var expected = SimulationRuntimeAdapter.accounting(authority.executions(), result.accounting().midPrice());
        var actual = result.accounting();
        same("runtime position", expected.position(), actual.position());
        same("runtime cash", expected.cash(), actual.cash());
        same("runtime fills", expected.fillCount(), actual.fillCount());
        same("runtime buy quantity", expected.buyQuantity(), actual.totalBuyQty());
        same("runtime sell quantity", expected.sellQuantity(), actual.totalSellQty());
        same("runtime MTM", expected.mtm(), actual.markToMarketPnL());
        same("runtime journal", result.orders(), ExecutionJournal.replay(result.journal()).view().orders());
        for (var order : authority.own()) {
            var own = result.orders().stream().filter(o -> o.rootId().equals(order.rootRequestId())).findFirst().orElseThrow();
            same("runtime CumQty", order.cumQuantity(), own.cumQty());
            same("runtime LeavesQty", order.remainingQuantity(), own.leavesQty());
        }
        if (result.risk().global().outstandingNotional() != 0) throw new IllegalStateException("settled runtime retains risk obligations");
        long riskPosition = result.risk().positions().values().stream().mapToLong(org.hft.risk.RiskSnapshot.Exposure::position).sum();
        same("runtime risk position", expected.position(), riskPosition);
    }
}
