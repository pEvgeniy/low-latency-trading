package org.hft.orderentry.ouch;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.hft.orderentry.ouch.OuchWire.code;
import static org.hft.orderentry.ouch.OuchWire.putAlpha;
import static org.hft.orderentry.ouch.OuchWire.reference;
import static org.hft.orderentry.ouch.OuchWire.require;
import static org.hft.orderentry.ouch.OuchWire.uint32;

/**
 * OUCH 5.0 host-bound messages, no SoupBinTCP. Price is uint64 wire bits in Price(4) units.
 */
public final class Ouch50Encoder {
    public sealed interface Request permits Enter, Cancel, Replace {
    }

    public record Enter(long userRefNum, char side, long quantity, String symbol, long price,
                        char timeInForce, char display, char capacity, char sweep, char crossType,
                        String clOrdId) implements Request {
    }

    public record Cancel(long userRefNum, long intendedTotalQuantity) implements Request {
    }

    public record Replace(long origUserRefNum, long userRefNum, long totalQuantity, long price,
                          char timeInForce, char display, char sweep, String clOrdId) implements Request {
    }

    public ByteBuffer encode(Request request) {
        ByteBuffer b;
        switch (request) {
            case Enter e -> {
                reference(e.userRefNum());
                size(e.quantity());
                b = ByteBuffer.allocate(47).order(ByteOrder.BIG_ENDIAN);
                b.put((byte) 'O').putInt((int) e.userRefNum()).put((byte) code(e.side(), "BSTE")).putInt((int) e.quantity());
                putAlpha(b, e.symbol(), 8, false);
                b.putLong(e.price()).put((byte) code(e.timeInForce(), "035E")) // GTT requires an unsupported ExpireTime appendage.
                        .put((byte) code(e.display(), "YNA")).put((byte) code(e.capacity(), "APRO"))
                        .put((byte) code(e.sweep(), "YN")).put((byte) code(e.crossType(), "NOCHSREA"));
                putAlpha(b, e.clOrdId(), 14, true);
            }
            case Cancel c -> {
                reference(c.userRefNum());
                uint32(c.intendedTotalQuantity());
                b = ByteBuffer.allocate(11).order(ByteOrder.BIG_ENDIAN);
                b.put((byte) 'X').putInt((int) c.userRefNum()).putInt((int) c.intendedTotalQuantity());
            }
            case Replace r -> {
                reference(r.origUserRefNum());
                reference(r.userRefNum());
                size(r.totalQuantity());
                require(r.userRefNum() > r.origUserRefNum(), "replacement ref must increase");
                b = ByteBuffer.allocate(40).order(ByteOrder.BIG_ENDIAN);
                b.put((byte) 'U').putInt((int) r.origUserRefNum()).putInt((int) r.userRefNum())
                        .putInt((int) r.totalQuantity()).putLong(r.price()).put((byte) code(r.timeInForce(), "035"))
                        .put((byte) code(r.display(), "YNA")).put((byte) code(r.sweep(), "YN"));
                putAlpha(b, r.clOrdId(), 14, true);
            }
        }
        b.putShort((short) 0);
        return b.flip().asReadOnlyBuffer();
    }

    private static void size(long quantity) {
        require(quantity > 0 && quantity < 1_000_000, "OUCH order size 1..999999");
    }
}
