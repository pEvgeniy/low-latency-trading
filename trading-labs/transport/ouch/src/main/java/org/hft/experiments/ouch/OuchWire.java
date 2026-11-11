package org.hft.experiments.ouch;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

final class OuchWire {
    private OuchWire() {
    }

    static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }

    static long u32(ByteBuffer b, int offset) {
        return Integer.toUnsignedLong(b.getInt(offset));
    }

    static void uint32(long value) {
        require(value >= 0 && value <= 0xffff_ffffL, "uint32 range");
    }

    static void reference(long value) {
        uint32(value);
        require(value != 0, "UserRefNum begins at 1");
    }

    static char code(char value, String allowed) {
        require(allowed.indexOf(value) >= 0, "invalid enum: " + value);
        return value;
    }

    static char code(ByteBuffer b, int offset, String allowed) {
        return code((char) Byte.toUnsignedInt(b.get(offset)), allowed);
    }

    static String alpha(ByteBuffer b, int offset, int length, boolean clOrdId) {
        byte[] bytes = new byte[length];
        b.get(offset, bytes);
        String value = new String(bytes, StandardCharsets.US_ASCII);
        alpha(value, length, clOrdId);
        return value;
    }

    static void alpha(String value, int length, boolean clOrdId) {
        require(value != null && value.length() <= length, "alpha field length");
        require(value.chars().allMatch(c -> clOrdId ? c == ' ' || c >= '0' && c <= '9'
                || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' : c >= 32 && c <= 126), "invalid alpha field");
    }

    static void putAlpha(ByteBuffer b, String value, int length, boolean clOrdId) {
        alpha(value, length, clOrdId);
        b.put(value.getBytes(StandardCharsets.US_ASCII));
        for (int i = value.length(); i < length; i++) b.put((byte) ' ');
    }

    static BigInteger unsigned(long bits) {
        return new BigInteger(Long.toUnsignedString(bits));
    }

    static BigDecimal price(long bits) {
        return new BigDecimal(unsigned(bits), 4).stripTrailingZeros();
    }

    static long limitPrice(BigDecimal value) {
        long units = value.movePointRight(4).longValueExact();
        require(units > 0 && units <= 1_999_999_900L, "lab supports Nasdaq positive limit prices only");
        return units;
    }
}
