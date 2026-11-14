package org.hft.experiments.treiber;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/** Intentionally ABA-unsafe when removed nodes are reused. */
public final class UnsafeTreiberStack {
    private final AtomicReference<Node> head = new AtomicReference<>();

    /** Only the exclusive owner of a detached node may push it, into one stack. */
    public void push(Node node) {
        Objects.requireNonNull(node);
        Node current;
        do {
            current = head.get();
            node.next = current;
        } while (!head.compareAndSet(current, node));
    }

    /** Returns null when empty. The returned node's next is not cleared. */
    public Node pop() { return pop(PopProbe.NONE); }

    Node pop(PopProbe probe) {
        while (true) {
            Node current = head.get();
            if (current == null) return null;
            Node next = current.next;
            probe.beforeCas(current, next, 0);
            boolean succeeded = head.compareAndSet(current, next);
            probe.afterCas(succeeded);
            if (succeeded) return current;
        }
    }

    Node head() { return head.get(); }
}
