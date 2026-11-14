package org.hft.experiments.fix;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Strict tag=value fixture bodies, '|' or SOH delimited. Deliberately NOT a full FIX wire parser. */
public final class Fix44Adapter {
    public record Request(OwnOrder.Action action, String clOrdId, String origClOrdId, String symbol,
                          OwnOrder.Side side, long orderQty, BigDecimal price) { }

    public FixMessage parseReport(String body) {
        var f = fields(body);
        return switch (required(f, 35)) {
            case "8" -> {
                allowed(f, Set.of(35, 37, 11, 41, 55, 54, 17, 150, 39, 38, 14, 151, 44, 32, 31, 43));
                var type = exec(required(f, 150));
                yield new FixMessage.ExecutionReport(required(f, 17), required(f, 37), required(f, 11),
                        f.getOrDefault(41, ""), required(f, 55), side(required(f, 54)), type,
                        status(required(f, 39)), quantity(f, 38), quantity(f, 14), quantity(f, 151), price(f, 44),
                        type == FixMessage.ExecType.TRADE ? quantity(f, 32) : optionalQuantity(f, 32),
                        type == FixMessage.ExecType.TRADE ? price(f, 31) : optionalPrice(f, 31));
            }
            case "9" -> {
                allowed(f, Set.of(35, 37, 11, 41, 39, 434, 102, 43));
                var action = switch (required(f, 434)) {
                    case "1" -> OwnOrder.Action.CANCEL;
                    case "2" -> OwnOrder.Action.REPLACE;
                    default -> throw invalid("CxlRejResponseTo");
                };
                yield new FixMessage.CancelReject(required(f, 37), required(f, 11), required(f, 41),
                        status(required(f, 39)), action, Math.toIntExact(quantity(f, 102)));
            }
            default -> throw invalid("unsupported report MsgType");
        };
    }

    public Request parseRequest(String body) {
        var f = fields(body);
        var action = switch (required(f, 35)) {
            case "D" -> OwnOrder.Action.NEW;
            case "F" -> OwnOrder.Action.CANCEL;
            case "G" -> OwnOrder.Action.REPLACE;
            default -> throw invalid("unsupported command MsgType");
        };
        allowed(f, action == OwnOrder.Action.CANCEL ? Set.of(35, 11, 41, 55, 54, 38)
                : Set.of(35, 11, 41, 55, 54, 38, 44, 40));
        if (action != OwnOrder.Action.CANCEL && !required(f, 40).equals("2")) throw invalid("only limit orders");
        if (action == OwnOrder.Action.NEW && f.containsKey(41)) throw invalid("New has OrigClOrdID");
        long quantity = quantity(f, 38);
        if (quantity == 0) throw invalid("zero request quantity");
        return new Request(action, OwnOrder.id(required(f, 11)), action == OwnOrder.Action.NEW ? ""
                : OwnOrder.id(required(f, 41)), OwnOrder.id(required(f, 55)), side(required(f, 54)), quantity,
                action == OwnOrder.Action.CANCEL ? BigDecimal.ZERO : OwnOrder.positivePrice(price(f, 44)));
    }

    /** registered is the tracker snapshot AFTER registering this local command, before any reply. */
    public String commandBody(OrderCommand command, OwnOrder registered) {
        var pending = registered.pending().orElseThrow();
        if (!pending.requestId().equals(command.requestId())) throw invalid("command not registered");
        String type = switch (pending.action()) { case NEW -> "D"; case CANCEL -> "F"; case REPLACE -> "G"; };
        return "35=" + type + "|11=" + pending.requestId() + "|"
                + (pending.action() == OwnOrder.Action.NEW ? "" : "41=" + pending.origClOrdId() + "|")
                + "55=" + registered.symbol() + "|54=" + (registered.side() == OwnOrder.Side.BUY ? "1" : "2")
                + "|38=" + pending.quantity() + "|"
                + (pending.action() == OwnOrder.Action.CANCEL ? "" : "40=2|44=" + pending.price().toPlainString() + "|");
    }

    public String reportBody(FixMessage message) {
        return switch (message) {
            case FixMessage.ExecutionReport r -> "35=8|37=" + r.orderId() + "|11=" + r.clOrdId() + "|"
                    + (r.origClOrdId().isEmpty() ? "" : "41=" + r.origClOrdId() + "|")
                    + "17=" + r.execId() + "|150=" + execCode(r.execType()) + "|39=" + statusCode(r.ordStatus())
                    + "|55=" + r.symbol() + "|54=" + (r.side() == OwnOrder.Side.BUY ? "1" : "2")
                    + "|38=" + r.orderQty() + "|14=" + r.cumQty() + "|151=" + r.leavesQty()
                    + "|44=" + r.price().toPlainString() + "|"
                    + (r.execType() == FixMessage.ExecType.TRADE ? "32=" + r.lastQty() + "|31=" + r.lastPx().toPlainString() + "|" : "");
            case FixMessage.CancelReject r -> "35=9|37=" + r.orderId() + "|11=" + r.clOrdId() + "|41=" + r.origClOrdId()
                    + "|39=" + statusCode(r.ordStatus()) + "|434=" + (r.responseTo() == OwnOrder.Action.CANCEL ? "1" : "2")
                    + "|102=" + r.reason() + "|";
        };
    }

    private static Map<Integer, String> fields(String body) {
        if (body == null || body.isEmpty()) throw invalid("empty body");
        if (body.indexOf('|') >= 0 && body.indexOf('\u0001') >= 0) throw invalid("mixed delimiters");
        char delimiter = body.indexOf('\u0001') >= 0 ? '\u0001' : '|';
        if (body.charAt(body.length() - 1) != delimiter) throw invalid("missing trailing delimiter");
        var fields = new HashMap<Integer, String>();
        for (String token : body.substring(0, body.length() - 1).split(delimiter == '|' ? "\\|" : "\u0001", -1)) {
            int separator = token.indexOf('=');
            if (separator <= 0 || separator == token.length() - 1) throw invalid("invalid field");
            String tagText = token.substring(0, separator);
            String value = token.substring(separator + 1);
            if (!tagText.matches("[1-9][0-9]*") || value.chars().anyMatch(c -> c < 32 || c > 126 || c == '=')) {
                throw invalid("invalid tag/value");
            }
            int tag = Integer.parseInt(tagText);
            if (fields.putIfAbsent(tag, value) != null) throw invalid("duplicate tag");
        }
        if (fields.containsKey(43) && !Set.of("Y", "N").contains(fields.get(43))) throw invalid("PossDupFlag");
        return fields;
    }
    private static void allowed(Map<Integer, String> fields, Set<Integer> tags) {
        if (!tags.containsAll(fields.keySet())) throw invalid("unsupported tag in logical body");
    }
    private static String required(Map<Integer, String> f, int tag) {
        String value = f.get(tag);
        if (value == null) throw invalid("missing tag " + tag);
        return value;
    }
    private static long quantity(Map<Integer, String> f, int tag) {
        String text = required(f, tag);
        if (!text.matches("[0-9]+")) throw invalid("whole-share quantity required");
        return Long.parseLong(text);
    }
    private static BigDecimal price(Map<Integer, String> f, int tag) {
        String text = required(f, tag);
        if (!text.matches("[0-9]+(\\.[0-9]+)?")) throw invalid("decimal price required");
        return new BigDecimal(text);
    }
    private static long optionalQuantity(Map<Integer, String> f, int tag) { return f.containsKey(tag) ? quantity(f, tag) : 0; }
    private static BigDecimal optionalPrice(Map<Integer, String> f, int tag) { return f.containsKey(tag) ? price(f, tag) : BigDecimal.ZERO; }
    private static OwnOrder.Side side(String code) {
        return switch (code) { case "1" -> OwnOrder.Side.BUY; case "2" -> OwnOrder.Side.SELL; default -> throw invalid("Side"); };
    }
    private static FixMessage.ExecType exec(String code) {
        return switch (code) {
            case "0" -> FixMessage.ExecType.NEW; case "F" -> FixMessage.ExecType.TRADE;
            case "6" -> FixMessage.ExecType.PENDING_CANCEL; case "4" -> FixMessage.ExecType.CANCELED;
            case "E" -> FixMessage.ExecType.PENDING_REPLACE; case "5" -> FixMessage.ExecType.REPLACED;
            case "8" -> FixMessage.ExecType.REJECTED; default -> throw invalid("ExecType");
        };
    }
    private static String execCode(FixMessage.ExecType type) {
        return switch (type) {
            case NEW -> "0"; case TRADE -> "F"; case PENDING_CANCEL -> "6"; case CANCELED -> "4";
            case PENDING_REPLACE -> "E"; case REPLACED -> "5"; case REJECTED -> "8";
        };
    }
    private static FixMessage.OrdStatus status(String code) {
        return switch (code) {
            case "0" -> FixMessage.OrdStatus.NEW; case "1" -> FixMessage.OrdStatus.PARTIALLY_FILLED;
            case "2" -> FixMessage.OrdStatus.FILLED; case "4" -> FixMessage.OrdStatus.CANCELED;
            case "6" -> FixMessage.OrdStatus.PENDING_CANCEL; case "A" -> FixMessage.OrdStatus.PENDING_NEW;
            case "8" -> FixMessage.OrdStatus.REJECTED; case "E" -> FixMessage.OrdStatus.PENDING_REPLACE;
            default -> throw invalid("OrdStatus");
        };
    }
    private static String statusCode(FixMessage.OrdStatus status) {
        return switch (status) {
            case NEW -> "0"; case PARTIALLY_FILLED -> "1"; case FILLED -> "2"; case CANCELED -> "4";
            case PENDING_CANCEL -> "6"; case PENDING_NEW -> "A"; case REJECTED -> "8"; case PENDING_REPLACE -> "E";
        };
    }
    private static IllegalArgumentException invalid(String message) { return new IllegalArgumentException(message); }
}
