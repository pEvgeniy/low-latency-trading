package org.hft.experiments.itch;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * TotalView-ITCH 5.0. Exact lengths include the type byte, exclude Mold block length.
 */
public final class Itch50Decoder {
    public record Header(char type, int stockLocate, int trackingNumber, long timestampNanos) {
    }

    public sealed interface Message {
        Header header();
    }

    /**
     * References and match numbers retain unsigned 64-bit wire bits in a Java long.
     */
    public record Add(Header header, long orderReference, char side, long shares,
                      String stock, long price, String attribution) implements Message {
    }

    /**
     * E has printable='\0', executionPrice=0; C retains both fields, even when non-printable.
     */
    public record Execute(Header header, long orderReference, long shares, long matchNumber,
                          char printable, long executionPrice) implements Message {
    }

    public record Cancel(Header header, long orderReference, long shares) implements Message {
    }

    public record Delete(Header header, long orderReference) implements Message {
    }

    public record Replace(Header header, long oldReference, long newReference,
                          long shares, long price) implements Message {
    }

    /**
     * Known non-book messages: framing/header decoded, remaining content deliberately opaque.
     */
    public record Ignored(Header header) implements Message {
    }

    public Message decode(ByteBuffer input) {
        return decode(input, input.position(), input.remaining());
    }

    public Message decode(ByteBuffer input, int offset, int length) {
        ByteBuffer bytes = MoldUdp64Decoder.region(input, offset, length);
        if (!bytes.hasRemaining()) throw new IllegalArgumentException("empty ITCH message");
        char type = (char) Byte.toUnsignedInt(bytes.get(0));
        if (length != messageLength(type)) throw new IllegalArgumentException("wrong ITCH length for " + type);
        long timestamp = 0;
        for (int i = 5; i < 11; i++) timestamp = (timestamp << 8) | Byte.toUnsignedInt(bytes.get(i));
        var header = new Header(type, Short.toUnsignedInt(bytes.getShort(1)),
                Short.toUnsignedInt(bytes.getShort(3)), timestamp);
        return switch (type) {
            case 'A', 'F' -> {
                char side = (char) bytes.get(19);
                if (side != 'B' && side != 'S') throw new IllegalArgumentException("invalid ITCH side");
                yield new Add(header, bytes.getLong(11), side, u32(bytes, 20), ascii(bytes, 24, 8),
                        u32(bytes, 32), type == 'F' ? ascii(bytes, 36, 4) : "");
            }
            case 'E', 'C' -> {
                char printable = type == 'C' ? (char) bytes.get(31) : '\0';
                if (type == 'C' && printable != 'Y' && printable != 'N') {
                    throw new IllegalArgumentException("invalid ITCH printable flag");
                }
                yield new Execute(header, bytes.getLong(11), u32(bytes, 19), bytes.getLong(23),
                        printable, type == 'C' ? u32(bytes, 32) : 0);
            }
            case 'X' -> new Cancel(header, bytes.getLong(11), u32(bytes, 19));
            case 'D' -> new Delete(header, bytes.getLong(11));
            case 'U' -> new Replace(header, bytes.getLong(11), bytes.getLong(19), u32(bytes, 27), u32(bytes, 31));
            default -> new Ignored(header);
        };
    }

    /**
     * Fail closed on unknown types instead of silently skipping future book-affecting formats.
     */
    public static int messageLength(char type) {
        return switch (type) {
            case 'A' -> 36;
            case 'F', 'Q' -> 40;
            case 'E' -> 31;
            case 'C' -> 36;
            case 'X' -> 23;
            case 'D', 'B' -> 19;
            case 'U', 'V', 'J' -> 35;
            case 'S', 'W' -> 12;
            case 'R' -> 39;
            case 'H' -> 25;
            case 'Y', 'N' -> 20;
            case 'L' -> 26;
            case 'K' -> 28;
            case 'h' -> 21;
            case 'P' -> 44;
            case 'I' -> 50;
            case 'O' -> 48;
            default -> throw new IllegalArgumentException("unsupported ITCH type: " + type);
        };
    }

    private static long u32(ByteBuffer bytes, int offset) {
        return Integer.toUnsignedLong(bytes.getInt(offset));
    }

    private static String ascii(ByteBuffer bytes, int offset, int length) {
        byte[] text = new byte[length];
        for (int i = 0; i < length; i++) {
            byte value = bytes.get(offset + i);
            if (value < 32 || value > 126) throw new IllegalArgumentException("invalid ITCH alpha field");
            text[i] = value;
        }
        return new String(text, StandardCharsets.US_ASCII); // Preserve right padding.
    }
}
