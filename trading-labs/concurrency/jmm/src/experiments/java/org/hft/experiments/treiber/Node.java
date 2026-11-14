package org.hft.experiments.treiber;

import java.util.Objects;

/** Intrusive reusable node; callers must obey the stack's ownership contract. */
public final class Node {
    private final String value;
    // A removed node may be reused while an old reader still holds its reference.
    // Volatile makes those link reads/writes race-free; it does not prevent ABA.
    volatile Node next;

    public Node(String value) { this.value = Objects.requireNonNull(value); }
    public String value() { return value; }
    @Override public String toString() { return value; }
}
