package org.hft.simulation;

import org.hft.orders.ExecutionJournal;
import org.hft.matching.MatchingOrder;
import org.hft.marketdata.MatchingMarketData;
import org.hft.risk.*;
import org.hft.orderbook.*;
import java.util.*;

/** Exact assertions only at delivered/reconciled boundaries, never during deliberate delivery lag. */
final class SimulationInvariantChecker {
    static ReferenceAccountingLedger.Snapshot check(SimulatedExchange exchange, SimulatedTradingClient client) {
        exchange.engine.assertInvariants();
        var authoritative = MatchingMarketData.project(exchange.engine.snapshot());
        return check(authoritative, exchange.ownOrders(), exchange.executions(), client);
    }

    static ReferenceAccountingLedger.Snapshot check(BookSnapshot authoritative, List<MatchingOrder> ownOrders,
                                                     List<SimulatedExchange.Execution> executions, SimulatedTradingClient client) {
        same("L3 IDs/side/price/quantity/FIFO/aggregates", authoritative, client.book());
        var l2 = new L2Projection(authoritative).snapshot();
        same("L2", l2, new L2Projection(client.book()).snapshot());
        same("best bid", l2.bestBid(), new L2Projection(client.book()).snapshot().bestBid());
        same("best ask", l2.bestAsk(), new L2Projection(client.book()).snapshot().bestAsk());
        same("spread", l2.spreadTicks(), new L2Projection(client.book()).snapshot().spreadTicks());
        var strategy = client.quotes.snapshot();
        // The mark is the immutable MARKET INPUT, never an accounting field used to predict itself.
        long mark = client.lastObservation().map(org.hft.strategy.MarketSnapshot::midHalfTicks).orElse(0L);
        var ledger = ReferenceAccountingLedger.calculate(executions, mark);
        same("market mark", mark, strategy.midPrice());
        same("position", ledger.position(), strategy.position()); same("cash", ledger.cash(), strategy.cash());
        same("buy quantity", ledger.buyQuantity(), strategy.totalBuyQty()); same("sell quantity", ledger.sellQuantity(), strategy.totalSellQty());
        same("fill count", ledger.fillCount(), strategy.fillCount()); same("MTM", ledger.mtm(), strategy.markToMarketPnL());
        same("journal replay", client.risk.orders(), ExecutionJournal.replay(client.risk.journal()).view().orders());
        var risk = client.risk.snapshot(); long buy = 0, sell = 0, notional = 0;
        for (var authority : ownOrders) {
            var actual = client.risk.order(authority.rootRequestId());
            same("CumQty " + authority.rootRequestId(), authority.cumQuantity(), actual.cumQty());
            same("LeavesQty " + authority.rootRequestId(), authority.remainingQuantity(), actual.leavesQty());
            same("OrderQty", authority.totalQuantity(), actual.orderQty());
            same("side", authority.side().name(), actual.side().name());
            same("price", java.math.BigDecimal.valueOf(authority.priceTicks()).stripTrailingZeros(), actual.price());
            same("accepted request", authority.clientRequestId(), actual.acceptedClOrdId());
            same("exchange reference", "ME" + authority.orderId(), actual.exchangeOrderId());
            var status = authority.remainingQuantity() > 0 ? authority.cumQuantity() == 0 ? org.hft.orders.OwnOrder.Status.NEW : org.hft.orders.OwnOrder.Status.PARTIALLY_FILLED
                    : authority.cumQuantity() == authority.totalQuantity() ? org.hft.orders.OwnOrder.Status.FILLED : org.hft.orders.OwnOrder.Status.CANCELED;
            same("order status", status, actual.status());
            if (actual.pending().isPresent() || actual.reconciliationRequired()) throw new IllegalStateException("unresolved order at checkpoint " + actual.rootId());
            var exposure = risk.orders().get(authority.rootRequestId());
            same("order reserve", authority.remainingQuantity(), exposure == null ? 0L : exposure.reservedQty());
            long orderNotional = Math.multiplyExact(Math.multiplyExact(authority.remainingQuantity(), authority.priceTicks()), PreTradeRiskManager.MONEY_SCALE);
            same("order notional reserve", orderNotional, exposure == null ? 0L : exposure.reservedNotional());
            if (authority.side() == MatchingOrder.Side.BUY) buy = Math.addExact(buy, authority.remainingQuantity());
            else sell = Math.addExact(sell, authority.remainingQuantity());
            notional = Math.addExact(notional, Math.multiplyExact(Math.multiplyExact(authority.remainingQuantity(), authority.priceTicks()), PreTradeRiskManager.MONEY_SCALE));
        }
        var exposure = risk.positions().get(new RiskSnapshot.PositionKey("A", "TEST"));
        same("risk position", ledger.position(), exposure == null ? 0L : exposure.position());
        same("BUY commitments", buy, exposure == null ? 0L : exposure.outstandingBuyQty());
        same("SELL commitments", sell, exposure == null ? 0L : exposure.outstandingSellQty());
        same("worst long", Math.addExact(ledger.position(), buy), exposure == null ? 0L : exposure.worstLong());
        same("worst short", Math.subtractExact(ledger.position(), sell), exposure == null ? 0L : exposure.worstShort());
        same("notional", notional, risk.global().outstandingNotional());
        if (risk.orders().values().stream().anyMatch(e -> e.reservedQty() < 0) || risk.reservations().containsValue(RiskReservation.State.UNKNOWN)
                || risk.reservations().containsValue(RiskReservation.State.RESERVED) || client.gateway.status().queued() != 0)
            throw new IllegalStateException("unresolved/negative reservations at checkpoint");
        if (!client.market.view().tradingReady() || !client.gateway.status().tradingReady()) throw new IllegalStateException("checkpoint not ready");
        return ledger;
    }
    static void same(String field, Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) throw new IllegalStateException(field + " expected=" + expected + " actual=" + actual);
    }
}
