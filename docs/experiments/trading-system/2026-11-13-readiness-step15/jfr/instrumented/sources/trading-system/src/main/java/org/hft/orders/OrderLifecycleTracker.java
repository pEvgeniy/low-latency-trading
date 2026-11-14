package org.hft.orders;

import java.util.HashMap;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;

import static org.hft.orders.OwnOrder.*;

/**
 * Single-owner application tracker; all reads and writes require that owner.
 * One simulated venue/trading-day execution namespace per instance. No FIX session engine.
 * Validate a complete immutable candidate before committing indexes and journal; VM failures excluded.
 */
public final class OrderLifecycleTracker {
    public record View(boolean connected, boolean halted, List<OwnOrder> orders, int journalEntries) {
        public View { orders = List.copyOf(orders); }
    }

    private final Map<String, OwnOrder> orders = new LinkedHashMap<>();
    private final Map<String, String> requestRoots = new HashMap<>();
    private final Map<String, OrderReport> reports = new HashMap<>();
    private final Map<String, OrderUpdate> nativeReports = new HashMap<>();
    private ExecutionJournal journal;
    private boolean connected = true;
    private boolean halted;
    // Exactly the number of order recovery flags, including terminal orders; pending alone does not count.
    private int unresolvedOrders;

    public OrderLifecycleTracker() { this(new ExecutionJournal()); }

    private OrderLifecycleTracker(ExecutionJournal journal) { this.journal = journal; }

    public OwnOrder order(String rootId) {
        var order = orders.get(rootId);
        if (order == null) throw new NoSuchElementException("unknown own order: " + rootId);
        return order;
    }
    public View view() { return new View(connected, halted, List.copyOf(orders.values()), journal.size()); }

    /** Owner-only O(1) observation; connection/halt remain independent of the per-order recovery count. */
    public boolean reconciliationRequired() {
        return !connected || halted || unresolvedOrders != 0;
    }

    /** All single-order publications update the recovery count after validation, without a history scan. */
    private void putOrder(OwnOrder candidate) {
        var before = orders.get(candidate.rootId());
        int delta = (candidate.reconciliationRequired() ? 1 : 0)
                - (before != null && before.reconciliationRequired() ? 1 : 0);
        int next = Math.addExact(unresolvedOrders, delta);
        orders.put(candidate.rootId(), candidate);
        unresolvedOrders = next;
    }

    /** Rare bulk recovery transitions already traverse orders; rebuild after their existing replacement. */
    private void recountUnresolvedOrders() {
        int count = 0;
        for (var order : orders.values()) if (order.reconciliationRequired()) count = Math.incrementExact(count);
        unresolvedOrders = count;
    }

    public List<ExecutionJournal.Entry> journal() { return journal.entries(); }

    /** Owner-bound New candidate; preparation does not consume an ID or append to the live journal. */
    public static final class PreparedNew {
        private final OrderLifecycleTracker owner;
        private final int version;
        private final OwnOrder order;
        private final ExecutionJournal journal;

        private PreparedNew(OrderLifecycleTracker owner, OrderCommand.New command) {
            this.owner = owner;
            version = owner.journal.size();
            order = newOrder(command);
            journal = owner.journal.copy();
            journal.append(command);
        }

        public OwnOrder order() { owner.validate(this); return order; }

        /** Full detached accounting input, preserving insertion order. O(n); no index copies. */
        public List<OwnOrder> orders() {
            owner.validate(this);
            var preview = new ArrayList<OwnOrder>(owner.orders.size());
            preview.addAll(owner.orders.values());
            preview.add(order);
            return List.copyOf(preview);
        }
    }

    public PreparedNew prepareNew(OrderCommand.New command) {
        Objects.requireNonNull(command);
        require(!halted, "processing halted: reconciliation/resume required");
        validateCommand(command);
        return new PreparedNew(this, command);
    }

    private void validate(PreparedNew prepared) {
        Objects.requireNonNull(prepared);
        if (prepared.owner != this) throw new IllegalArgumentException("foreign prepared New");
        if (journal.size() != prepared.version || requestRoots.containsKey(prepared.order.rootId())
                || orders.containsKey(prepared.order.rootId()))
            throw new IllegalStateException("stale prepared New");
    }

    /** Owner-only publication after derived accounting validation; VM failures excluded. */
    public void commitNew(PreparedNew prepared) {
        validate(prepared);
        putOrder(prepared.order);
        requestRoots.put(prepared.order.rootId(), prepared.order.rootId());
        journal = prepared.journal;
    }

    /** Owner-bound, version-checked report candidate. No live maps or mutable nodes escape. */
    public static final class PreparedReport {
        private final OrderLifecycleTracker owner;
        private final int version;
        private final OwnOrder before, after;
        private final ExecutionJournal.Entry event;
        private final String key;
        private final ExecutionJournal journal;

        private PreparedReport(OrderLifecycleTracker owner, OwnOrder before, OwnOrder after,
                               ExecutionJournal.Entry event, String key) {
            this.owner = owner; this.version = owner.journal.size();
            this.before = before; this.after = after; this.event = event; this.key = key;
            journal = owner.journal.copy();
            journal.append(event);
        }

        public OwnOrder before() { owner.validate(this); return before; }
        public OwnOrder after() { owner.validate(this); return after; }

        /** Detached full accounting input with exactly one substituted immutable order. O(n). */
        public List<OwnOrder> orders() {
            owner.validate(this);
            var preview = new ArrayList<OwnOrder>(owner.orders.size());
            for (var order : owner.orders.values()) preview.add(order == before ? after : order);
            return List.copyOf(preview);
        }
    }

    /** Validates a native/FIX report without changing orders, deduplication or journal. Empty means exact duplicate. */
    public Optional<PreparedReport> prepareReport(ExecutionJournal.Entry event) {
        Objects.requireNonNull(event);
        require(!halted, "processing halted: reconciliation/resume required");
        return switch (event) {
            case OrderReport message -> {
                String key = switch (message) {
                    case OrderReport.ExecutionReport report -> "exec:" + report.execId();
                    case OrderReport.CancelReject reject -> "reject:" + reject.clOrdId();
                };
                var old = reports.get(key);
                if (old != null) {
                    require(old.equals(message), "conflicting duplicate report");
                    yield Optional.empty();
                }
                String root = requestRoots.get(message.clOrdId());
                if (root == null) throw new NoSuchElementException("unknown ClOrdID");
                var before = order(root);
                var after = switch (message) {
                    case OrderReport.ExecutionReport report -> execution(before, report);
                    case OrderReport.CancelReject reject -> cancelReject(before, reject);
                };
                yield Optional.of(new PreparedReport(this, before, after, event, key));
            }
            case OrderUpdate update -> {
                var old = nativeReports.get(update.eventId());
                if (old != null) {
                    require(old.equals(update), "conflicting native update");
                    yield Optional.empty();
                }
                String root = requestRoots.get(update.clOrdId());
                if (root == null) throw new NoSuchElementException("unknown native client reference");
                var before = order(root);
                yield Optional.of(new PreparedReport(this, before, nativeUpdate(before, update), event, update.eventId()));
            }
            default -> throw new IllegalArgumentException("report required");
        };
    }

    private void validate(PreparedReport report) {
        Objects.requireNonNull(report);
        if (report.owner != this) throw new IllegalArgumentException("foreign prepared report");
        if (journal.size() != report.version || orders.get(report.before.rootId()) != report.before)
            throw new IllegalStateException("stale prepared report");
    }

    /** Publish only after the caller has validated derived accounting. Owner-only; VM failures excluded. */
    public void commitReport(PreparedReport report) {
        validate(report);
        putOrder(report.after);
        if (report.event instanceof OrderReport message) reports.put(report.key, message);
        else nativeReports.put(report.key, (OrderUpdate) report.event);
        journal = report.journal;
    }

    private boolean applyReport(ExecutionJournal.Entry event) {
        var report = prepareReport(event);
        if (report.isEmpty()) return false;
        commitReport(report.orElseThrow());
        return true;
    }

    /** Isolated candidate: indexes are copied; the journal forks its immutable prefix in O(1). */
    public OrderLifecycleTracker copy() {
        long started = org.hft.telemetry.TransactionProbe.ENABLED ? System.nanoTime() : 0;
        var candidate = new OrderLifecycleTracker(journal.copy());
        candidate.orders.putAll(orders); candidate.requestRoots.putAll(requestRoots);
        candidate.reports.putAll(reports); candidate.nativeReports.putAll(nativeReports);
        candidate.connected = connected; candidate.halted = halted;
        candidate.unresolvedOrders = unresolvedOrders;
        if (org.hft.telemetry.TransactionProbe.ENABLED) org.hft.telemetry.TransactionProbe.record(
                org.hft.telemetry.TransactionProbe.Operation.TRACKER_COPY, started,
                (long) orders.size() + requestRoots.size() + reports.size() + nativeReports.size());
        return candidate;
    }

    /** false means an exact duplicate report: no accounting change and no second journal entry. */
    public boolean on(ExecutionJournal.Entry entry) {
        Objects.requireNonNull(entry);
        require(!halted || entry instanceof ExecutionJournal.Reconciliation || entry instanceof ExecutionJournal.Resume
                || entry instanceof ExecutionJournal.Connection || entry instanceof ExecutionJournal.LocalNotSent,
                "processing halted: reconciliation/resume required");
        switch (entry) {
            case OrderCommand command -> {
                if (command instanceof OrderCommand.New request) {
                    commitNew(prepareNew(request));
                    return true;
                }
                command(command);
            }
            case OrderReport message -> { return applyReport(message); }
            case ExecutionJournal.Connection connection -> {
                require(connection.connected() != connected, "duplicate connection transition");
                if (!connection.connected()) {
                    orders.replaceAll((id, order) -> order.terminal() && order.pending().isEmpty() ? order
                            : withRecovery(order, true));
                    recountUnresolvedOrders();
                }
                connected = connection.connected();
            }
            case ExecutionJournal.Reconciliation authority -> reconcile(authority);
            case OrderUpdate update -> { return applyReport(update); }
            case ExecutionJournal.Halt ignored -> {
                // A locally proven NOT_SENT New has no exchange identity and no commitment.
                // An exchange cannot reconcile an order it never received. Keep this proof through
                // a later account-wide halt; SENT/UNKNOWN and exchange-rejected orders still recover.
                var notSent = new java.util.HashSet<String>();
                for (var recorded : journal.entries()) if (recorded instanceof ExecutionJournal.LocalNotSent n) notSent.add(n.requestId());
                orders.replaceAll((id, order) -> withRecovery(order, !locallyUnsentNew(order, notSent)));
                recountUnresolvedOrders();
                halted = true;
            }
            case ExecutionJournal.Resume ignored -> {
                require(halted && connected && unresolvedOrders == 0,
                        "authority has not resolved all orders");
                halted = false;
            }
            case ExecutionJournal.LocalNotSent notSent -> {
                String root = requestRoots.get(notSent.requestId());
                require(root != null, "unknown local request");
                var order = order(root);
                var request = order.pending().orElseThrow(() -> new IllegalArgumentException("local request already resolved"));
                require(request.requestId().equals(notSent.requestId()) && !request.acknowledged(), "local send proof disagrees with state");
                boolean isNew = request.action() == Action.NEW;
                require(!isNew || order.status() == Status.PENDING_NEW, "new request already acknowledged");
                var candidate = new OwnOrder(order.rootId(), order.acceptedClOrdId(), order.exchangeOrderId(),
                        order.symbol(), order.side(), isNew ? Status.REJECTED : order.status(), order.orderQty(), order.cumQty(),
                        isNew ? 0 : order.leavesQty(), order.price(), order.lastQty(), order.lastPx(), Optional.empty(),
                        order.reconciliationRequired());
                putOrder(candidate);
            }
        }
        journal.append(entry);
        return true;
    }

    private void validateCommand(OrderCommand command) {
        require(connected && unresolvedOrders == 0,
                "disconnected or unresolved reconciliation: commands blocked");
        require(!requestRoots.containsKey(command.requestId()), "ClOrdID already used");
    }

    private static OwnOrder newOrder(OrderCommand.New request) {
        return new OwnOrder(request.requestId(), request.requestId(), "",
                request.symbol(), request.side(), Status.PENDING_NEW, request.quantity(), 0, request.quantity(),
                request.price(), 0, java.math.BigDecimal.ZERO,
                Optional.of(new Pending(Action.NEW, request.requestId(), "", request.quantity(), request.price(), false)), false);
    }

    private void command(OrderCommand command) {
        validateCommand(command);
        OwnOrder candidate;
        switch (command) {
            case OrderCommand.New ignored -> throw new IllegalStateException("New requires prepared publication");
            case OrderCommand.Cancel request -> {
                var order = actionable(request.rootId());
                candidate = withPending(order, new Pending(Action.CANCEL, request.requestId(), order.acceptedClOrdId(),
                        order.orderQty(), order.price(), false));
            }
            case OrderCommand.Replace request -> {
                var order = actionable(request.rootId());
                candidate = withPending(order, new Pending(Action.REPLACE, request.requestId(), order.acceptedClOrdId(),
                        request.quantity(), request.price(), false));
            }
        }
        putOrder(candidate);
        requestRoots.put(command.requestId(), candidate.rootId());
    }

    private OwnOrder actionable(String root) {
        var order = order(root);
        require(!order.terminal() && order.status() != Status.PENDING_NEW && order.pending().isEmpty(),
                "order not actionable or request already pending");
        return order;
    }

    private OwnOrder nativeUpdate(OwnOrder order, OrderUpdate update) {
        require(order.symbol().equals(update.symbol()) && order.side() == update.side(), "native instrument/side");
        var pending = order.pending();
        var status = order.status();
        String accepted = order.acceptedClOrdId();
        String exchangeId = order.exchangeOrderId();
        long qty = order.orderQty(), cum = order.cumQty(), leaves = order.leavesQty(), lastQty = order.lastQty();
        var price = order.price();
        var lastPx = order.lastPx();
        switch (update.kind()) {
            case ACCEPTED -> {
                require(status == Status.PENDING_NEW && update.clOrdId().equals(accepted) && update.quantity() == qty,
                        "unexpected native acceptance");
                require(!update.exchangeOrderId().isEmpty(), "native OrderID");
                improvedPrice(order.side(), update.price(), price);
                price = update.price(); exchangeId = update.exchangeOrderId();
                status = update.dead() ? Status.CANCELED : Status.NEW;
                leaves = update.dead() ? 0 : qty;
                pending = Optional.empty();
            }
            case FILL, REDUCED -> {
                require(!order.terminal() && status != Status.PENDING_NEW && update.clOrdId().equals(accepted),
                        "native update on inactive version");
                require(update.quantity() > 0 && update.quantity() <= leaves, "native overfill/decrement");
                leaves -= update.quantity();
                if (update.kind() == OrderUpdate.Kind.FILL) {
                    require(update.price().signum() > 0, "native fill price");
                    cum += update.quantity(); lastQty = update.quantity(); lastPx = update.price();
                    status = leaves == 0 ? Status.FILLED : Status.PARTIALLY_FILLED;
                } else {
                    // A partial reduction amends current total liability; a full cancel preserves its final remainder.
                    if (leaves == 0) status = Status.CANCELED;
                    else { qty -= update.quantity(); status = cum == 0 ? Status.NEW : Status.PARTIALLY_FILLED; }
                    if (leaves == 0 || pending.filter(p -> p.action() == Action.CANCEL).isPresent()) pending = Optional.empty();
                }
            }
            case REPLACED -> {
                var request = matchingPending(order, update.clOrdId(), update.origClOrdId(), Action.REPLACE);
                require(!order.terminal(), "native replace on terminal order");
                qty = Math.max(request.quantity(), cum);
                require(update.quantity() == qty - cum || (update.dead() && update.quantity() == 0), "native remaining quantity");
                improvedPrice(order.side(), update.price(), request.price());
                require(!update.exchangeOrderId().isEmpty(), "native replacement OrderID");
                exchangeId = update.exchangeOrderId(); accepted = request.requestId(); price = update.price();
                leaves = update.dead() ? 0 : update.quantity();
                status = update.dead() ? Status.CANCELED : leaves == 0 ? Status.FILLED : cum == 0 ? Status.NEW : Status.PARTIALLY_FILLED;
                pending = Optional.empty();
            }
            case REJECTED -> {
                var request = pending.orElseThrow(() -> new IllegalArgumentException("native rejection without request"));
                require(request.requestId().equals(update.clOrdId()), "native rejection request");
                require(request.action() != Action.CANCEL, "OUCH J is not Cancel Reject");
                if (request.action() == Action.NEW) { status = Status.REJECTED; leaves = 0; exchangeId = "NONE"; }
                pending = Optional.empty();
            }
            case CANCEL_PENDING, CANCEL_REJECTED -> {
                var request = matchingPending(order, update.clOrdId(), update.origClOrdId(), Action.CANCEL);
                if (update.kind() == OrderUpdate.Kind.CANCEL_PENDING) {
                    require(!request.acknowledged() && !order.terminal(), "native pending cancel");
                    pending = Optional.of(new Pending(Action.CANCEL, request.requestId(), request.origClOrdId(),
                            request.quantity(), request.price(), true));
                } else pending = Optional.empty();
            }
        }
        return new OwnOrder(order.rootId(), accepted, exchangeId, order.symbol(), order.side(), status,
                qty, cum, leaves, price, lastQty, lastPx, pending, order.reconciliationRequired());
    }

    private static void improvedPrice(Side side, java.math.BigDecimal accepted, java.math.BigDecimal requested) {
        require(accepted.signum() > 0 && (side == Side.BUY ? accepted.compareTo(requested) <= 0
                : accepted.compareTo(requested) >= 0), "accepted price is worse than requested");
    }

    private OwnOrder execution(OwnOrder order, OrderReport.ExecutionReport report) {
        require(order.symbol().equals(report.symbol()) && order.side() == report.side(), "instrument/side mismatch");
        if (!order.exchangeOrderId().isEmpty()) require(order.exchangeOrderId().equals(report.orderId()), "OrderID mismatch");
        else require(!report.orderId().equals("NONE") || report.execType() == OrderReport.ExecType.REJECTED, "missing OrderID");
        if (!report.origClOrdId().isEmpty()) {
            require(order.rootId().equals(requestRoots.get(report.origClOrdId())), "unknown OrigClOrdID");
        }
        var pending = order.pending();
        String accepted = order.acceptedClOrdId();
        long qty = order.orderQty();
        long cum = order.cumQty();
        long leaves = order.leavesQty();
        var price = order.price();
        var status = order.status();
        long lastQty = order.lastQty();
        var lastPx = order.lastPx();
        switch (report.execType()) {
            case NEW, REJECTED -> {
                require(status == Status.PENDING_NEW && report.clOrdId().equals(accepted)
                        && report.origClOrdId().isEmpty(), "unexpected New/Rejected");
                status = report.execType() == OrderReport.ExecType.NEW ? Status.NEW : Status.REJECTED;
                leaves = status == Status.REJECTED ? 0 : qty;
                pending = Optional.empty();
            }
            case PENDING_CANCEL, PENDING_REPLACE -> {
                Action action = report.execType() == OrderReport.ExecType.PENDING_CANCEL ? Action.CANCEL : Action.REPLACE;
                var request = matchingPending(order, report.clOrdId(), report.origClOrdId(), action);
                require(!request.acknowledged() && !order.terminal(), "unexpected pending acknowledgement");
                pending = Optional.of(new Pending(action, request.requestId(), request.origClOrdId(),
                        request.quantity(), request.price(), true));
            }
            case TRADE -> {
                require(!order.terminal() && status != Status.PENDING_NEW && report.clOrdId().equals(accepted),
                        "trade on inactive/unaccepted version");
                require(report.lastQty() <= leaves, "overfill");
                cum = Math.addExact(cum, report.lastQty());
                leaves = qty - cum;
                status = cum == qty ? Status.FILLED : Status.PARTIALLY_FILLED;
                lastQty = report.lastQty(); lastPx = report.lastPx();
            }
            case CANCELED -> {
                matchingPending(order, report.clOrdId(), report.origClOrdId(), Action.CANCEL);
                require(!order.terminal(), "cancel cannot undo a completed fill");
                status = Status.CANCELED;
                leaves = 0;
                pending = Optional.empty();
            }
            case REPLACED -> {
                var request = matchingPending(order, report.clOrdId(), report.origClOrdId(), Action.REPLACE);
                require(!order.terminal(), "replace on terminal order");
                // A reduction below raced CumQty is a stop-executing request, never a negative LeavesQty.
                qty = Math.max(request.quantity(), cum);
                price = request.price();
                accepted = request.requestId();
                leaves = qty - cum;
                status = leaves == 0 ? Status.FILLED : cum == 0 ? Status.NEW : Status.PARTIALLY_FILLED;
                pending = Optional.empty();
            }
        }
        var candidate = new OwnOrder(order.rootId(), accepted, report.orderId(), order.symbol(), order.side(),
                status, qty, cum, leaves, price, lastQty, lastPx, pending, order.reconciliationRequired());
        require(report.orderQty() == qty && report.cumQty() == cum && report.leavesQty() == leaves
                && report.price().equals(price), "report quantity/price accounting mismatch");
        require(report.ordStatus() == wireStatus(candidate), "OrdStatus mismatch");
        return candidate;
    }

    private OwnOrder cancelReject(OwnOrder order, OrderReport.CancelReject report) {
        matchingPending(order, report.clOrdId(), report.origClOrdId(), report.responseTo());
        if (report.reason() == 1) { // Unknown Order is uncertainty, not evidence that it is canceled.
            require(report.ordStatus() == OrderReport.OrdStatus.REJECTED, "unknown-order reject status");
            require(report.orderId().equals("NONE") || report.orderId().equals(order.exchangeOrderId()), "OrderID mismatch");
            return withRecovery(order, true);
        }
        require(report.orderId().equals(order.exchangeOrderId()), "OrderID mismatch");
        var candidate = new OwnOrder(order.rootId(), order.acceptedClOrdId(), order.exchangeOrderId(), order.symbol(),
                order.side(), order.status(), order.orderQty(), order.cumQty(), order.leavesQty(), order.price(),
                order.lastQty(), order.lastPx(), Optional.empty(), order.reconciliationRequired());
        require(report.ordStatus() == wireStatus(candidate), "Cancel Reject status disagrees with known fills");
        return candidate;
    }

    private static Pending matchingPending(OwnOrder order, String requestId, String orig, Action action) {
        var pending = order.pending().orElseThrow(() -> new IllegalArgumentException("no pending request"));
        require(pending.action() == action && pending.requestId().equals(requestId)
                && pending.origClOrdId().equals(orig), "request chain mismatch");
        return pending;
    }

    private void reconcile(ExecutionJournal.Reconciliation authority) {
        require(connected, "reconciliation requires connected authority");
        var order = order(authority.rootId());
        require(order.reconciliationRequired(), "order does not require reconciliation");
        require(authority.status() != Status.PENDING_NEW, "authority must resolve pending state");
        require(!authority.executionCorrection() || halted, "execution correction requires halted authority boundary");
        require(authority.executionCorrection() || authority.cumQty() >= order.cumQty(), "authority loses known executions");
        if (order.status() == Status.FILLED && !authority.executionCorrection()) {
            require(authority.status() == Status.FILLED && authority.acceptedClOrdId().equals(order.acceptedClOrdId())
                    && authority.orderQty() == order.orderQty(), "authority cannot resurrect a known completed version");
        }
        var price = order.price();
        long quantity = order.orderQty();
        boolean newVersion = !authority.acceptedClOrdId().equals(order.acceptedClOrdId());
        if (newVersion) {
            var request = order.pending().orElseThrow(() -> new IllegalArgumentException("unknown authority version"));
            require(request.action() == Action.REPLACE && request.requestId().equals(authority.acceptedClOrdId()),
                    "unknown authority version");
            price = request.price(); quantity = Math.max(request.quantity(), authority.cumQty());
        }
        if (newVersion || order.status() == Status.PENDING_NEW) {
            improvedPrice(order.side(), authority.price(), price);
            price = authority.price();
        }
        require(authority.price().equals(price) && authority.orderQty() == quantity, "authority version parameters");
        require(newVersion || order.exchangeOrderId().isEmpty() || order.exchangeOrderId().equals(authority.exchangeOrderId()), "authority OrderID");
        var candidate = new OwnOrder(order.rootId(), authority.acceptedClOrdId(), authority.exchangeOrderId(),
                order.symbol(), order.side(), authority.status(), authority.orderQty(), authority.cumQty(), authority.leavesQty(),
                authority.price(), authority.executionCorrection() ? 0 : order.lastQty(),
                authority.executionCorrection() ? java.math.BigDecimal.ZERO : order.lastPx(), Optional.empty(), false);
        putOrder(candidate);
    }

    private static OwnOrder withPending(OwnOrder order, Pending pending) {
        return new OwnOrder(order.rootId(), order.acceptedClOrdId(), order.exchangeOrderId(), order.symbol(), order.side(),
                order.status(), order.orderQty(), order.cumQty(), order.leavesQty(), order.price(), order.lastQty(),
                order.lastPx(), Optional.of(pending), order.reconciliationRequired());
    }
    private static OwnOrder withRecovery(OwnOrder order, boolean required) {
        return new OwnOrder(order.rootId(), order.acceptedClOrdId(), order.exchangeOrderId(), order.symbol(), order.side(),
                order.status(), order.orderQty(), order.cumQty(), order.leavesQty(), order.price(), order.lastQty(),
                order.lastPx(), order.pending(), required);
    }

    private static boolean locallyUnsentNew(OwnOrder order, java.util.Set<String> notSent) {
        return order.status() == Status.REJECTED && order.exchangeOrderId().isEmpty() && order.pending().isEmpty()
                && notSent.contains(order.rootId());
    }
    public static OrderReport.OrdStatus wireStatus(OwnOrder order) {
        if (order.pending().isPresent() && order.pending().get().acknowledged()) {
            return order.pending().get().action() == Action.CANCEL
                    ? OrderReport.OrdStatus.PENDING_CANCEL : OrderReport.OrdStatus.PENDING_REPLACE;
        }
        return OrderReport.OrdStatus.valueOf(order.status().name());
    }
    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }
}
