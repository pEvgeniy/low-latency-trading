package org.hft.experiments.treiber;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

public final class TreiberAbaExperiment {
    public record Result(boolean staleCasSucceeded, boolean abaDetected, boolean stackCorrupted,
                         List<String> remaining, List<Boolean> casOutcomes, List<Integer> attemptedStamps,
                         boolean removedNodeResurrected, String firstPopped) { }

    private TreiberAbaExperiment() { }

    public static Result unsafe() throws InterruptedException {
        UnsafeTreiberStack stack = new UnsafeTreiberStack();
        return scenario(stack::push, stack::pop, stack::pop, stack::head);
    }

    public static Result stamped() throws InterruptedException {
        StampedTreiberStack stack = new StampedTreiberStack();
        return scenario(stack::push, stack::pop, stack::pop, () -> stack.head().node());
    }

    private static Result scenario(Consumer<Node> push, Supplier<Node> pop,
                                   Function<PopProbe, Node> observedPop, Supplier<Node> head)
            throws InterruptedException {
        Node a = new Node("A");
        Node b = new Node("B");
        Node c = new Node("C");
        push.accept(c);
        push.accept(b);
        push.accept(a); // A -> B -> C; stamped head=(A,3).
        CountDownLatch captured = new CountDownLatch(1);
        CountDownLatch abaDone = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        List<Boolean> outcomes = new ArrayList<>(); // Owned only by first actor until join.
        List<Integer> stamps = new ArrayList<>();
        Node[] firstPopped = new Node[1];
        PopProbe probe = new PopProbe() {
            @Override public void beforeCas(Node current, Node next, int stamp) {
                stamps.add(stamp);
                if (stamps.size() == 1) {
                    require(current == a && next == b, "Expected initial A -> B");
                    captured.countDown();
                    await(abaDone);
                    if (failure.get() != null) throw new IllegalStateException("Peer failed", failure.get());
                } else {
                    require(current == a && next == c, "Retry must re-read A -> C");
                }
            }
            @Override public void afterCas(boolean succeeded) { outcomes.add(succeeded); }
        };
        Thread first = new Thread(() -> {
            try {
                firstPopped[0] = observedPop.apply(probe);
            } catch (Throwable e) {
                failure.compareAndSet(null, e);
            } finally {
                captured.countDown();
            }
        }, "treiber-first");
        Thread second = new Thread(() -> {
            try {
                await(captured);
                if (failure.get() != null) return;
                require(pop.get() == a, "Second actor must pop A");
                require(pop.get() == b, "Second actor must pop B");
                push.accept(a); // Reuse identical A, now A -> C. B stays removed.
                require(chain(head.get()).equals(List.of(a, c)), "Expected A -> C after ABA");
            } catch (Throwable e) {
                failure.compareAndSet(null, e);
            } finally {
                abaDone.countDown();
            }
        }, "treiber-second");
        first.setDaemon(true);
        second.setDaemon(true);
        try {
            first.start();
            second.start();
            first.join(10_000);
            second.join(10_000);
            require(!first.isAlive() && !second.isAlive(), "Actor timeout");
            if (failure.get() != null) throw new IllegalStateException("Treiber actor failed", failure.get());
        } finally {
            first.interrupt();
            second.interrupt();
        }
        require(firstPopped[0] == a, "First actor must eventually pop A");
        List<Node> remaining = chain(head.get());
        boolean staleSucceeded = outcomes.getFirst();
        boolean detected = !staleSucceeded && stamps.size() == 2 && !stamps.get(0).equals(stamps.get(1));
        return new Result(staleSucceeded, detected, !remaining.equals(List.of(c)),
                remaining.stream().map(Node::value).toList(), List.copyOf(outcomes), List.copyOf(stamps),
                remaining.contains(b), firstPopped[0].value());
    }

    /** Diagnostic traversal only while writers are quiescent. Identity checks also detect cycles. */
    static List<Node> chain(Node head) {
        Set<Node> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        List<Node> nodes = new ArrayList<>();
        for (Node current = head; current != null; current = current.next) {
            require(seen.add(current), "Cycle in stack");
            nodes.add(current);
        }
        return List.copyOf(nodes);
    }

    private static void await(CountDownLatch latch) {
        try {
            require(latch.await(5, TimeUnit.SECONDS), "Latch timeout");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Actor interrupted", e);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }

    public static String report(Result unsafe, Result stamped) {
        return "Experiment: LLT-006.3 — Treiber Stack ABA\n\n"
                + section("AtomicReference", unsafe) + "\n" + section("AtomicStampedReference", stamped);
    }

    private static String section(String name, Result result) {
        return name + ":\n  Stale CAS: " + (result.staleCasSucceeded() ? "SUCCESS" : "FAILED")
                + "\n  ABA detected: " + result.abaDetected()
                + "\n  Stack corrupted: " + result.stackCorrupted() + "\n";
    }

    public static void main(String[] args) throws InterruptedException {
        if (args.length != 0) throw new IllegalArgumentException("Usage: no arguments");
        Result unsafe = unsafe();
        Result stamped = stamped();
        require(unsafe.staleCasSucceeded() && !unsafe.abaDetected() && unsafe.stackCorrupted()
                && unsafe.removedNodeResurrected() && unsafe.remaining().equals(List.of("B", "C")),
                "Unexpected unsafe outcome");
        require(!stamped.staleCasSucceeded() && stamped.abaDetected() && !stamped.stackCorrupted()
                && stamped.casOutcomes().equals(List.of(false, true)) && stamped.remaining().equals(List.of("C")),
                "Unexpected stamped outcome");
        System.out.print(report(unsafe, stamped));
    }
}
