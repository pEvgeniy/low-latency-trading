package org.hft.orderentry.ouch;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.hft.orderentry.ouch.OuchWire.alpha;
import static org.hft.orderentry.ouch.OuchWire.code;
import static org.hft.orderentry.ouch.OuchWire.reference;
import static org.hft.orderentry.ouch.OuchWire.require;
import static org.hft.orderentry.ouch.OuchWire.u32;

/**
 * Detached validated records. uint64 fields retain their bits in long; uint32 fields widen to positive long.
 */
public final class Ouch50Decoder {
    public sealed interface Message permits Acknowledged, Executed, Canceled, Rejected, CancelPending, CancelReject, BrokenTrade {
        long timestamp();

        long userRefNum();
    }

    public record Terms(char side, long quantity, String symbol, long price, char timeInForce, char display,
                        long orderReference, char capacity, char sweep, char crossType, char state, String clOrdId) {
    }

    /**
     * type is A or U; origUserRefNum is zero for A.
     */
    public record Acknowledged(char type, long timestamp, long origUserRefNum, long userRefNum,
                               Terms terms) implements Message {
    }

    public record Executed(long timestamp, long userRefNum, long quantity, long price, char liquidity,
                           long matchNumber) implements Message {
    }

    public record Canceled(long timestamp, long userRefNum, long decrement, char reason) implements Message {
    }

    public record Rejected(long timestamp, long userRefNum, int reason, String clOrdId) implements Message {
    }

    public record CancelPending(long timestamp, long userRefNum) implements Message {
    }

    public record CancelReject(long timestamp, long userRefNum) implements Message {
    }

    public record BrokenTrade(long timestamp, long userRefNum, long matchNumber, char reason,
                              String clOrdId) implements Message {
    }

    public Message decode(ByteBuffer input) {
        return decode(input, input.position(), input.remaining());
    }

    public Message decode(ByteBuffer input, int offset, int length) {
        require(offset >= 0 && length > 0 && offset <= input.limit() && length <= input.limit() - offset, "OUCH region");
        var b = input.slice(offset, length).order(ByteOrder.BIG_ENDIAN);
        char type = (char) Byte.toUnsignedInt(b.get(0));
        int fixed = switch (type) {
            case 'A' -> 62;
            case 'U' -> 66;
            case 'E' -> 34;
            case 'C' -> 18;
            case 'J' -> 29;
            case 'P', 'I' -> 13;
            case 'B' -> 36;
            default -> throw new IllegalArgumentException("unknown OUCH type");
        };
        appendage(b, fixed, type != 'A' && type != 'U' && type != 'E');
        long timestamp = b.getLong(1), ref = u32(b, 9);
        reference(ref);
        require(Long.compareUnsigned(timestamp, 86_400_000_000_000L) < 0, "timestamp outside day");
        return switch (type) {
            case 'A' -> new Acknowledged(type, timestamp, 0, ref, terms(b, 13));
            case 'U' -> {
                long replacement = u32(b, 13);
                reference(replacement);
                require(replacement > ref, "non-increasing replacement reference");
                yield new Acknowledged(type, timestamp, ref, replacement, terms(b, 17));
            }
            case 'E' -> new Executed(timestamp, ref, u32(b, 13), b.getLong(17),
                    code(b, 25, "ACeHiJjkKLMmNnOpqRrtu07812359"), b.getLong(26));
            case 'C' -> new Canceled(timestamp, ref, u32(b, 13), code(b, 17, "DEFGHIKQSTUXZe"));
            case 'J' -> {
                int reason = Short.toUnsignedInt(b.getShort(13));
                require(reason >= 1 && reason <= 0x33 || reason == 0x40, "invalid reject reason");
                yield new Rejected(timestamp, ref, reason, alpha(b, 15, 14, true));
            }
            case 'P' -> new CancelPending(timestamp, ref);
            case 'I' -> new CancelReject(timestamp, ref);
            case 'B' -> new BrokenTrade(timestamp, ref, b.getLong(13), code(b, 21, "ECSX"), alpha(b, 22, 14, true));
            default -> throw new AssertionError();
        };
    }

    private static Terms terms(ByteBuffer b, int side) {
        return new Terms(code(b, side, "BSTE"), u32(b, side + 1), alpha(b, side + 5, 8, false), b.getLong(side + 13),
                code(b, side + 21, "0356E"), code(b, side + 22, "YNAZ"), b.getLong(side + 23),
                code(b, side + 31, "APRO"), code(b, side + 32, "YN"), code(b, side + 33, "NOCHSREA"),
                code(b, side + 34, "LD"), alpha(b, side + 35, 14, true));
    }

    private static void appendage(ByteBuffer b, int fixed, boolean optional) {
        require(b.limit() >= fixed, "truncated OUCH message");
        if (b.limit() == fixed && optional) return;
        require(b.limit() >= fixed + 2, "truncated Appendage Length");
        int appendage = Short.toUnsignedInt(b.getShort(fixed));
        require(b.limit() == fixed + 2 + appendage, "Appendage Length mismatch/trailing bytes");
        // Do not silently ignore potentially semantic options (e.g. UserRefIdx or price type).
        require(appendage == 0, "nonzero optional appendages are outside this codec subset");
    }
}
