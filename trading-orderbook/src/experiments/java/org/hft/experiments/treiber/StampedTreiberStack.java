package org.hft.experiments.treiber;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicStampedReference;

/** ABA-resistant while a stale reader cannot observe a reused reference+stamp pair. */
public final class StampedTreiberStack {
    private final AtomicStampedReference<Node> head = new AtomicStampedReference<>(null, 0);

    /** Only the exclusive owner of a detached node may push it, into one stack. */
    public void push(Node node) {
        Objects.requireNonNull(node);
        int[] stampHolder = new int[1];
        while (true) {
            Node current = head.get(stampHolder);
            int stamp = stampHolder[0];
            node.next = current;
            if (head.compareAndSet(current, node, stamp, stamp + 1)) return;
        }
    }

    /** Returns null when empty; an empty pop does not change the stamp. */
    public Node pop() { return pop(PopProbe.NONE); }

    Node pop(PopProbe probe) {
        int[] stampHolder = new int[1];
        while (true) {
            Node current = head.get(stampHolder);
            int stamp = stampHolder[0];
            if (current == null) return null;
            Node next = current.next;
            probe.beforeCas(current, next, stamp);
            boolean succeeded = head.compareAndSet(current, next, stamp, stamp + 1);
            probe.afterCas(succeeded);
            if (succeeded) return current;
            // Re-read both head+stamp and next; never reuse an old successor.
        }
    }

    record Head(Node node, int stamp) { }
    Head head() {
        int[] stampHolder = new int[1];
        Node node = head.get(stampHolder);
        return new Head(node, stampHolder[0]);
    }
}
