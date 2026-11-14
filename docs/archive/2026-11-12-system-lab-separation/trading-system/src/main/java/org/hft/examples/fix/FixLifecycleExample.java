package org.hft.examples.fix;

import org.hft.orders.*;
import org.hft.orderentry.fix.Fix44Adapter;

/** Deterministic strategy-facing facade: no clock, random scheduling, threads or real exchange. */
public final class FixLifecycleExample {
    private final OrderLifecycleTracker tracker = new OrderLifecycleTracker();
    private final Fix44Adapter adapter = new Fix44Adapter();

    public String submit(OrderCommand command) {
        tracker.on(command);
        String root = switch (command) {
            case OrderCommand.New request -> request.requestId();
            case OrderCommand.Cancel request -> request.rootId();
            case OrderCommand.Replace request -> request.rootId();
        };
        return adapter.commandBody(command, tracker.order(root));
    }
    public boolean receive(String logicalBody) { return tracker.on(adapter.parseReport(logicalBody)); }
    public OrderLifecycleTracker tracker() { return tracker; }

    public static void main(String[] args) {
        var strategy = new FixLifecycleExample();
        var exchange = new MockExchange();
        var price = new java.math.BigDecimal("250.50");
        exchange.receive(strategy.submit(new OrderCommand.New("N1", "TEST", OwnOrder.Side.BUY, 100, price)));
        strategy.receive(exchange.acknowledgeNew("N1"));
        strategy.receive(exchange.fill("N1", 40, price));
        exchange.receive(strategy.submit(new OrderCommand.Cancel("C1", "N1")));
        strategy.receive(exchange.acknowledgePending("N1"));
        String fill20 = exchange.fill("N1", 20, price);
        strategy.receive(fill20);
        strategy.receive(exchange.complete("N1"));
        boolean duplicateApplied = strategy.receive(fill20);
        var order = strategy.tracker().order("N1");
        System.out.printf("status=%s CumQty=%d LeavesQty=%d canceledRemainder=%d duplicateApplied=%s%n",
                order.status(), order.cumQty(), order.leavesQty(), order.canceledRemainder(), duplicateApplied);
        boolean replayMatches = strategy.tracker().view().equals(ExecutionJournal.replay(strategy.tracker().journal()).view());
        System.out.println("deterministicReplayMatches=" + replayMatches);
        if (order.status() != OwnOrder.Status.CANCELED || order.cumQty() != 60 || order.leavesQty() != 0
                || order.canceledRemainder() != 40 || duplicateApplied || !replayMatches) {
            throw new IllegalStateException("lifecycle demo mismatch");
        }
    }
}
