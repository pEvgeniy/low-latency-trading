package org.hft.experiments.linearizability;

import org.hft.experiments.treiber.Node;
import org.hft.experiments.treiber.StampedTreiberStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;

/** External recorder: uses public stack methods only, fresh nodes, and per-thread histories. */
public final class TreiberHistoryRecorder {
    public List<HistoryOperation> record(ExecutorService workers, int threads,
                                         int operationsPerThread, long seed) throws Exception {
        if (threads < 2 || threads > 3 || operationsPerThread < 1
                || (long) threads * operationsPerThread > LinearizabilityChecker.MAX_OPERATIONS) {
            throw new IllegalArgumentException("Use 2-3 threads and at most 10 total operations");
        }
        var stack = new StampedTreiberStack();
        var clock = new AtomicLong();
        var start = new CountDownLatch(1);
        List<Future<List<HistoryOperation>>> tasks = new ArrayList<>();
        try {
            for (int thread = 0; thread < threads; thread++) {
                int threadId = thread;
                tasks.add(workers.submit(() -> {
                    var random = new SplittableRandom(seed + threadId);
                    List<HistoryOperation> local = new ArrayList<>();
                    if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Start timeout");
                    for (int index = 0; index < operationsPerThread; index++) {
                        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                        long id = (long) threadId * operationsPerThread + index + 1;
                        boolean push = random.nextBoolean();
                        // Prepare payload before invocation; convert the popped payload after response.
                        Node argument = push ? new Node(Long.toString(id)) : null;
                        switch (random.nextInt(3)) {
                            case 0 -> Thread.yield();
                            case 1 -> LockSupport.parkNanos(random.nextLong(1, 20_001));
                            default -> { }
                        }
                        long invocation;
                        long response;
                        Node popped = null;
                        if (push) {
                            invocation = clock.incrementAndGet();
                            stack.push(argument);
                            response = clock.incrementAndGet();
                        } else {
                            invocation = clock.incrementAndGet();
                            popped = stack.pop();
                            response = clock.incrementAndGet();
                        }
                        local.add(new HistoryOperation(id, threadId,
                                push ? OperationType.PUSH : OperationType.POP,
                                push ? id : null, popped == null ? null : Long.valueOf(popped.value()),
                                invocation, response));
                    }
                    return local;
                }));
            }
            start.countDown();
            List<HistoryOperation> history = new ArrayList<>();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            for (var task : tasks) {
                history.addAll(task.get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS));
            }
            history.sort(Comparator.comparingLong(HistoryOperation::invocationOrder));
            return List.copyOf(history);
        } finally {
            start.countDown();
            for (var task : tasks) task.cancel(true);
        }
    }
}
