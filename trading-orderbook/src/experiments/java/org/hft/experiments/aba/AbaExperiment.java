package org.hft.experiments.aba;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicStampedReference;

/** Deterministic ABA demonstration, not a throughput benchmark. */
public final class AbaExperiment {
    public enum Value { A, B, C }

    public record IntegerResult(int initialRead, int beforeCas, boolean casSucceeded, int finalValue) { }
    public record StampedResult(Value initialRead, int initialStamp, Value beforeCas,
                                int stampBeforeCas, boolean casSucceeded, Value finalValue,
                                int finalStamp) { }

    private AbaExperiment() { }

    public static IntegerResult atomicInteger() throws InterruptedException {
        // A=1, B=2, C=3. Only the first actor owns these result holders.
        AtomicInteger value = new AtomicInteger(1);
        int[] observed = new int[2];
        boolean[] success = new boolean[1];
        runOrdered(
                () -> observed[0] = value.get(),
                () -> {
                    require(value.compareAndSet(1, 2), "A -> B failed");
                    require(value.compareAndSet(2, 1), "B -> A failed");
                },
                () -> {
                    observed[1] = value.get();
                    // Keep the original expectation even though ABA has happened.
                    success[0] = value.compareAndSet(observed[0], 3);
                });
        return new IntegerResult(observed[0], observed[1], success[0], value.get());
    }

    public static StampedResult stampedReference() throws InterruptedException {
        AtomicStampedReference<Value> value = new AtomicStampedReference<>(Value.A, 0);
        Value[] observed = new Value[2];
        int[] initialStamp = new int[1];
        int[] stampBeforeCas = new int[1];
        boolean[] success = new boolean[1];
        runOrdered(
                // Read reference and stamp together, not with two separate getters.
                () -> observed[0] = value.get(initialStamp),
                () -> {
                    require(value.compareAndSet(Value.A, Value.B, 0, 1), "(A,0) -> (B,1) failed");
                    // Restore the very same A reference, but keep advancing the stamp.
                    require(value.compareAndSet(Value.B, Value.A, 1, 2), "(B,1) -> (A,2) failed");
                },
                () -> {
                    observed[1] = value.get(stampBeforeCas);
                    success[0] = value.compareAndSet(observed[0], Value.C,
                            initialStamp[0], initialStamp[0] + 1);
                });
        int[] finalStamp = new int[1];
        Value finalValue = value.get(finalStamp);
        return new StampedResult(observed[0], initialStamp[0], observed[1], stampBeforeCas[0],
                success[0], finalValue, finalStamp[0]);
    }

    /** Two actors: read -> ABA -> stale CAS, with no timing assumptions. */
    private static void runOrdered(Runnable read, Runnable aba, Runnable staleCas)
            throws InterruptedException {
        CountDownLatch readDone = new CountDownLatch(1);
        CountDownLatch abaDone = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread first = new Thread(() -> {
            try {
                read.run();
                readDone.countDown();
                await(abaDone);
                if (failure.get() == null) staleCas.run();
            } catch (Throwable e) {
                failure.compareAndSet(null, e);
            } finally {
                readDone.countDown(); // Release peer even when reading fails.
            }
        }, "aba-first");
        Thread second = new Thread(() -> {
            try {
                await(readDone);
                if (failure.get() == null) aba.run();
            } catch (Throwable e) {
                failure.compareAndSet(null, e);
            } finally {
                abaDone.countDown();
            }
        }, "aba-second");
        first.setDaemon(true);
        second.setDaemon(true);
        try {
            first.start();
            second.start();
            first.join(10_000);
            second.join(10_000);
            require(!first.isAlive() && !second.isAlive(), "Actor timeout");
            if (failure.get() != null) throw new IllegalStateException("ABA actor failed", failure.get());
        } finally {
            // Interruptible latch waits also let an interrupted coordinator cancel actors.
            first.interrupt();
            second.interrupt();
        }
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        require(latch.await(5, TimeUnit.SECONDS), "Latch timeout");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }

    public static void main(String[] args) throws InterruptedException {
        if (args.length != 0) throw new IllegalArgumentException("Usage: no arguments");
        IntegerResult plain = atomicInteger();
        StampedResult stamped = stampedReference();
        require(plain.equals(new IntegerResult(1, 1, true, 3)), "Unexpected AtomicInteger outcome");
        require(stamped.equals(new StampedResult(Value.A, 0, Value.A, 2, false, Value.A, 2)),
                "Unexpected AtomicStampedReference outcome");
        System.out.println("LLT-006.2 — ABA (A=1, B=2, C=3 for AtomicInteger)");
        System.out.println("AtomicInteger: A -> B -> A; stale CAS A -> C");
        System.out.println(plain);
        System.out.println("AtomicStampedReference: (A,0) -> (B,1) -> (A,2); stale CAS (A,0) -> (C,1)");
        System.out.println(stamped);
    }
}
