package org.hft.simulation;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.function.UnaryOperator;

/** Versioned, length-prefixed UTF-8 tokens. Records use declared component order; map keys sort by canonical bytes. */
public final class CanonicalSnapshotSerializer {
    private CanonicalSnapshotSerializer() { }
    public static String serialize(Object value) { return serialize(value, UnaryOperator.identity()); }
    /** Stable schema type names allow code packages to evolve without changing persisted checksums. */
    public static String serialize(Object value, UnaryOperator<String> typeNames) {
        var b = new StringBuilder("LLT024-CANONICAL-v1\n"); append(b, value, typeNames); return b.toString();
    }
    public static String sha256(String canonical) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
    private static void token(StringBuilder b, String value) { b.append(value.length()).append(':').append(value); }
    private static void append(StringBuilder b, Object value, UnaryOperator<String> typeNames) {
        Objects.requireNonNull(value, "canonical null");
        if (value instanceof String s) { b.append('s'); token(b, s); }
        else if (value instanceof BigDecimal d) { b.append('d'); token(b, d.stripTrailingZeros().toPlainString()); }
        else if (value instanceof Long || value instanceof Integer || value instanceof Boolean) { b.append('n'); token(b, value.toString()); }
        else if (value instanceof Enum<?> e) { b.append('e'); token(b, typeNames.apply(e.getDeclaringClass().getName())); token(b, e.name()); }
        else if (value instanceof Optional<?> o) { b.append(o.isPresent() ? "o1" : "o0"); o.ifPresent(v -> append(b, v, typeNames)); }
        else if (value instanceof OptionalLong o) { b.append(o.isPresent() ? "l1" : "l0"); if (o.isPresent()) append(b, o.getAsLong(), typeNames); }
        else if (value instanceof List<?> l) { b.append('[').append(l.size()).append(':'); l.forEach(v -> append(b, v, typeNames)); b.append(']'); }
        else if (value instanceof Map<?, ?> m) {
            b.append('{').append(m.size()).append(':');
            m.entrySet().stream().sorted(Comparator.comparing(e -> serialize(e.getKey(), typeNames))).forEach(e -> { append(b, e.getKey(), typeNames); append(b, e.getValue(), typeNames); }); b.append('}');
        } else if (value.getClass().isRecord()) {
            b.append('r'); token(b, typeNames.apply(value.getClass().getName()));
            for (var component : value.getClass().getRecordComponents()) {
                token(b, component.getName());
                try { var accessor = component.getAccessor(); accessor.setAccessible(true); append(b, accessor.invoke(value), typeNames); }
                catch (ReflectiveOperationException failure) { throw new IllegalArgumentException("canonical record", failure); }
            }
        } else throw new IllegalArgumentException("unsupported canonical type: " + value.getClass().getName());
    }
}
