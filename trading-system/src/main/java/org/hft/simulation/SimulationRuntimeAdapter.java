package org.hft.simulation;

import org.hft.gateway.GatewayControl;
import org.hft.gateway.GatewayStatus;
import org.hft.gateway.KillReason;
import org.hft.gateway.ReconciliationResult;
import org.hft.marketdata.MatchingMarketData;
import org.hft.marketdata.itch.ItchSessionReceiver;
import org.hft.matching.AllocationPolicy;
import org.hft.matching.MatchingCommand;
import org.hft.matching.MatchingOrder;
import org.hft.orderbook.BookSnapshot;
import org.hft.orders.ExecutionJournal;
import org.hft.orders.OrderCommand;
import org.hft.orders.OrderUpdate;
import org.hft.orders.OwnOrder;
import org.hft.risk.OrderGateway;
import org.hft.risk.RiskSnapshot;
import org.hft.strategy.StrategySnapshot;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Runtime integration boundary for the existing simulator. Mutable components never escape.
 * Each Client/Exchange instance is confined to its respective runtime owner thread.
 */
public final class SimulationRuntimeAdapter {
    private SimulationRuntimeAdapter() {
    }

    public record ClientSnapshot(BookSnapshot book, List<OwnOrder> orders, List<ExecutionJournal.Entry> journal,
                                 StrategySnapshot accounting, RiskSnapshot risk, GatewayStatus gateway,
                                 long duplicateReports) {
        public ClientSnapshot {
            orders = List.copyOf(orders);
            journal = List.copyOf(journal);
        }
    }

    public static final class Client {
        private final SimulatedTradingClient client;

        public Client(OrderGateway transport, LongSupplier clock) {
            client = new SimulatedTradingClient(transport, clock, 4096, 1000, 1000);
        }

        public void market(SyntheticItch.Packet packet, ItchSessionReceiver.Feed feed) {
            client.market(packet, feed);
        }

        public boolean marketReady() {
            return client.market.view().tradingReady();
        }

        public void own(long sequence, OrderUpdate update) {
            client.own(sequence, update);
        }

        public void evaluate() {
            client.evaluate();
        }

        public void tradingReady(boolean ready) {
            client.risk.tradingReady(ready);
        }

        public void disconnect() {
            client.gateway.onTransportDisconnected();
        }

        public void reconnect() {
            client.gateway.onTransportReconnected();
        }

        public void pauseOwnReports() {
            client.pauseOwnReports();
        }

        public boolean reconciliationRequired() {
            return client.risk.reconciliationRequired();
        }

        public long beginReconciliation() {
            return client.gateway.beginReconciliation();
        }

        public boolean reconcile(ReconciliationResult result, List<SimulatedExchange.OwnDelivery> archive, long horizon) {
            return client.reconcile(result, archive, horizon);
        }

        public boolean reset(GatewayControl.ResetAuthorization authorization) {
            return client.gateway.reset(authorization);
        }

        public void kill() {
            client.gateway.activateKillSwitch(KillReason.OPERATOR);
        }

        public void drain() {
            client.gateway.drain();
        }

        public boolean settled() {
            return client.risk.orders().stream().allMatch(o -> o.terminal() && o.pending().isEmpty() && !o.reconciliationRequired())
                    && client.gateway.queuedCommandCount() == 0;
        }

        /**
         * Suspended/terminal boundary only, never ACTIVE telemetry.
         */
        public ClientSnapshot snapshot() {
            return new ClientSnapshot(client.book(), client.risk.orders(), client.risk.journal(), client.quotes.snapshot(),
                    client.risk.snapshot(), client.gateway.status(), client.duplicateReports);
        }
    }

    public static final class Exchange {
        private final SimulatedExchange exchange;

        public Exchange(AllocationPolicy policy, Consumer<SimulatedExchange.Publication> sink) {
            exchange = new SimulatedExchange(policy, sink);
        }

        public void receive(OrderCommand command) {
            exchange.receive(command);
        }

        public void external(MatchingCommand command) {
            exchange.external(command);
        }

        public List<SyntheticItch.Packet> replay(long first, int count) {
            return exchange.replay(first, count);
        }

        public SyntheticItch.Packet heartbeat() {
            return exchange.heartbeat();
        }

        public List<SimulatedExchange.OwnDelivery> ownArchive() {
            return exchange.ownArchive();
        }

        public List<ExecutionJournal.Reconciliation> authority() {
            return exchange.authority();
        }

        public long nextOwnSequence() {
            return exchange.nextOwnSequence();
        }

        public List<MatchingOrder> ownOrders() {
            return exchange.ownOrders();
        }

        public List<SimulatedExchange.Execution> executions() {
            return exchange.executions();
        }

        public BookSnapshot book() {
            return MatchingMarketData.project(exchange.engine.snapshot());
        }

        public void assertInvariants() {
            exchange.engine.assertInvariants();
        }
    }

    public static ReferenceAccountingLedger.Snapshot accounting(List<SimulatedExchange.Execution> executions, long midHalfTicks) {
        return ReferenceAccountingLedger.calculate(executions, midHalfTicks);
    }
}
