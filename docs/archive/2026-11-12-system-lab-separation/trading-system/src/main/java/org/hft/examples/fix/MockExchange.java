package org.hft.examples.fix;

import org.hft.orders.*;
import org.hft.orderentry.fix.Fix44Adapter;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Independent scripted exchange state; tests explicitly choose fill/ack ordering. No matching engine. */
public final class MockExchange {
    private static final class Order {
        String accepted;
        String exchangeId;
        String symbol;
        OwnOrder.Side side;
        long quantity;
        long cum;
        BigDecimal price;
        boolean acknowledged;
        boolean closed;
        boolean pendingAcknowledged;
        Fix44Adapter.Request pending;
    }
    private final Fix44Adapter adapter = new Fix44Adapter();
    private final Map<String, Order> orders = new HashMap<>();
    private final Map<String, String> aliases = new HashMap<>();
    private final Set<String> requests = new HashSet<>();
    private int nextOrder = 1;
    private int nextExecution = 1;

    public void receive(String body) {
        var request = adapter.parseRequest(body);
        if (requests.contains(request.clOrdId())) throw new IllegalArgumentException("duplicate client request");
        if (request.action() == OwnOrder.Action.NEW) {
            var order = new Order();
            order.accepted = request.clOrdId(); order.symbol = request.symbol(); order.side = request.side();
            order.exchangeId = "X" + nextOrder++; order.quantity = request.orderQty(); order.price = request.price();
            order.pending = request;
            orders.put(request.clOrdId(), order);
            aliases.put(request.clOrdId(), request.clOrdId());
        } else {
            String root = aliases.get(request.origClOrdId());
            if (root == null) throw new IllegalArgumentException("unknown order");
            var order = orders.get(root);
            if (!order.accepted.equals(request.origClOrdId()) || order.pending != null || order.closed
                    || !order.symbol.equals(request.symbol()) || order.side != request.side()) {
                throw new IllegalArgumentException("invalid mock request");
            }
            order.pending = request;
            order.pendingAcknowledged = false;
        }
        requests.add(request.clOrdId());
    }

    public String acknowledgeNew(String root) {
        var order = get(root);
        require(order.pending != null && order.pending.action() == OwnOrder.Action.NEW, "not pending New");
        order.acknowledged = true;
        order.pending = null;
        return report(order, OrderReport.ExecType.NEW, order.accepted, "", OrderReport.OrdStatus.NEW, 0, BigDecimal.ZERO);
    }

    public String rejectNew(String root) {
        var order = get(root);
        require(!order.acknowledged && !order.closed, "not pending New");
        order.closed = true; order.pending = null;
        return report(order, OrderReport.ExecType.REJECTED, order.accepted, "", OrderReport.OrdStatus.REJECTED, 0, BigDecimal.ZERO);
    }

    public String acknowledgePending(String root) {
        var order = get(root);
        var request = modification(order);
        require(!order.pendingAcknowledged && !order.closed, "not awaiting pending acknowledgement");
        order.pendingAcknowledged = true;
        return report(order, request.action() == OwnOrder.Action.CANCEL ? OrderReport.ExecType.PENDING_CANCEL
                        : OrderReport.ExecType.PENDING_REPLACE, request.clOrdId(), request.origClOrdId(),
                status(order), 0, BigDecimal.ZERO);
    }

    public String fill(String root, long quantity, BigDecimal price) {
        var order = get(root);
        price = OrderValidation.positivePrice(price);
        require(order.acknowledged && !order.closed && quantity > 0 && quantity <= order.quantity - order.cum, "invalid fill");
        order.cum += quantity;
        if (order.cum == order.quantity) order.closed = true;
        return report(order, OrderReport.ExecType.TRADE, order.accepted, "", status(order), quantity, price);
    }

    public String complete(String root) {
        var order = get(root);
        var request = modification(order);
        if (order.closed) return rejectModification(root, 0);
        order.pending = null; order.pendingAcknowledged = false;
        OrderReport.ExecType type;
        OrderReport.OrdStatus status;
        if (request.action() == OwnOrder.Action.CANCEL) {
            order.closed = true;
            type = OrderReport.ExecType.CANCELED; status = OrderReport.OrdStatus.CANCELED;
        } else {
            order.accepted = request.clOrdId();
            aliases.put(order.accepted, root);
            order.quantity = Math.max(request.orderQty(), order.cum);
            order.price = request.price();
            order.closed = order.quantity == order.cum;
            type = OrderReport.ExecType.REPLACED; status = status(order);
        }
        return report(order, type, request.clOrdId(), request.origClOrdId(), status, 0, BigDecimal.ZERO);
    }

    public String rejectModification(String root, int reason) {
        require(reason != 1, "unknown-order uncertainty is injected as a separate test report");
        var order = get(root);
        var request = modification(order);
        order.pending = null; order.pendingAcknowledged = false;
        return adapter.reportBody(new OrderReport.CancelReject(order.exchangeId, request.clOrdId(),
                request.origClOrdId(), status(order), request.action(), reason));
    }

    private String report(Order order, OrderReport.ExecType type, String clOrdId, String orig,
                          OrderReport.OrdStatus status, long lastQty, BigDecimal lastPx) {
        long leaves = order.closed ? 0 : order.quantity - order.cum;
        return adapter.reportBody(new OrderReport.ExecutionReport("E" + nextExecution++, order.exchangeId, clOrdId,
                orig, order.symbol, order.side, type, status, order.quantity, order.cum, leaves, order.price, lastQty, lastPx));
    }
    private static OrderReport.OrdStatus status(Order order) {
        if (order.pendingAcknowledged) return order.pending.action() == OwnOrder.Action.CANCEL
                ? OrderReport.OrdStatus.PENDING_CANCEL : OrderReport.OrdStatus.PENDING_REPLACE;
        return order.cum == order.quantity ? OrderReport.OrdStatus.FILLED
                : order.cum > 0 ? OrderReport.OrdStatus.PARTIALLY_FILLED : OrderReport.OrdStatus.NEW;
    }
    private Order get(String root) {
        var order = orders.get(root);
        if (order == null) throw new IllegalArgumentException("unknown mock order");
        return order;
    }
    private static Fix44Adapter.Request modification(Order order) {
        require(order.pending != null && order.pending.action() != OwnOrder.Action.NEW, "no pending modification");
        return order.pending;
    }
    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }
}
