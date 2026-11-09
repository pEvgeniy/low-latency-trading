package org.hft.experiments.linearizability;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class LinearizabilityCheckerTest {
    private final LinearizabilityChecker checker = new LinearizabilityChecker();

    record Example(String name, boolean expected, List<HistoryOperation> history) {
        @Override public String toString() { return name; }
    }

    static HistoryOperation push(long id, long value, long invocation, long response) {
        return new HistoryOperation(id, (int) id, OperationType.PUSH, value, null, invocation, response);
    }

    static HistoryOperation pop(long id, Long result, long invocation, long response) {
        return new HistoryOperation(id, (int) id, OperationType.POP, null, result, invocation, response);
    }

    static Example example(String name, boolean expected, HistoryOperation... operations) {
        return new Example(name, expected, List.of(operations));
    }

    static Stream<Example> examples() {
        return Stream.of(
                example("empty history", true),
                example("empty pop", true, pop(1, null, 1, 2)),
                example("push then matching pop", true, push(1, 10, 1, 2), pop(2, 10L, 3, 4)),
                example("push then wrong pop", false, push(1, 10, 1, 2), pop(2, 20L, 3, 4)),
                example("sequential pushes violate LIFO", false,
                        push(1, 10, 1, 2), push(2, 20, 3, 4), pop(3, 10L, 5, 6)),
                example("sequential LIFO", true,
                        push(1, 10, 1, 2), push(2, 20, 3, 4), pop(3, 20L, 5, 6), pop(4, 10L, 7, 8)),
                example("overlapping pushes top 10 requires backtracking", true,
                        push(1, 10, 1, 4), push(2, 20, 2, 3), pop(3, 10L, 5, 6), pop(4, 20L, 7, 8)),
                example("overlapping pushes top 20", true,
                        push(1, 10, 1, 4), push(2, 20, 2, 3), pop(3, 20L, 5, 6)),
                example("pop completes before overlapping push returns", true,
                        push(1, 10, 1, 4), pop(2, 10L, 2, 3)),
                example("empty pop before overlapping push", true,
                        push(1, 10, 1, 4), pop(2, null, 2, 3)),
                example("equal values are two distinct pushes", true,
                        push(1, 10, 1, 2), push(2, 10, 3, 4), pop(3, 10L, 5, 6), pop(4, 10L, 7, 8)),
                example("real-time pop cannot consume a future push", false,
                        pop(1, 10L, 1, 2), push(2, 10, 3, 4)),
                example("pop cannot invent a value", false, pop(1, 10L, 1, 2)),
                example("completed push forbids empty pop", false,
                        push(1, 10, 1, 2), pop(2, null, 3, 4)),
                example("one push cannot satisfy two pops", false,
                        push(1, 10, 1, 2), pop(2, 10L, 3, 6), pop(3, 10L, 4, 5)),
                example("must include even an unmatched final pop", false,
                        push(1, 10, 1, 2), pop(2, 10L, 3, 4), pop(3, 10L, 5, 6)),
                example("long boundaries and payload extremes", true,
                        push(1, Long.MIN_VALUE, Long.MAX_VALUE - 3, Long.MAX_VALUE - 2),
                        pop(2, Long.MIN_VALUE, Long.MAX_VALUE - 1, Long.MAX_VALUE)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("examples")
    void deterministicHistories(Example example) {
        assertEquals(example.expected(), checker.isLinearizable(example.history()));
        var reversed = new ArrayList<>(example.history());
        Collections.reverse(reversed);
        assertEquals(example.expected(), checker.isLinearizable(reversed), "Input list is not a timeline");
    }

    @Test
    void modelComparesByValueAndCopiesDoNotLeakState() {
        var model = new SequentialStackModel();
        assertTrue(model.apply(push(1, 1000, 1, 2)));
        assertFalse(model.apply(pop(2, 999L, 3, 4)));
        var branch = model.copy();
        assertTrue(branch.apply(pop(3, Long.valueOf("1000"), 5, 6)));
        assertTrue(branch.apply(pop(4, null, 7, 8)));
        assertTrue(model.apply(pop(5, 1000L, 9, 10)), "Original survives branch mutation");
        assertTrue(model.apply(pop(6, null, 11, 12)));
    }

    @Test
    void rejectsMalformedCallsAndHistories() {
        assertThrows(NullPointerException.class,
                () -> new HistoryOperation(1, 0, null, null, null, 1, 2));
        assertThrows(IllegalArgumentException.class,
                () -> new HistoryOperation(0, 0, OperationType.POP, null, null, 1, 2));
        assertThrows(IllegalArgumentException.class,
                () -> new HistoryOperation(1, -1, OperationType.POP, null, null, 1, 2));
        assertThrows(IllegalArgumentException.class, () -> pop(1, null, 2, 2));
        assertThrows(IllegalArgumentException.class, () -> pop(1, null, 0, 2));
        assertThrows(IllegalArgumentException.class,
                () -> new HistoryOperation(1, 0, OperationType.PUSH, null, null, 1, 2));
        assertThrows(IllegalArgumentException.class,
                () -> new HistoryOperation(1, 0, OperationType.PUSH, 10L, 1L, 1, 2));
        assertThrows(IllegalArgumentException.class,
                () -> new HistoryOperation(1, 0, OperationType.POP, 10L, null, 1, 2));
        assertThrows(IllegalArgumentException.class,
                () -> checker.isLinearizable(List.of(push(1, 10, 1, 2), pop(1, 10L, 3, 4))));
        assertThrows(IllegalArgumentException.class,
                () -> checker.isLinearizable(List.of(push(1, 10, 1, 2), pop(2, 10L, 2, 3))));
        assertThrows(IllegalArgumentException.class, () -> checker.isLinearizable(List.of(
                new HistoryOperation(1, 0, OperationType.PUSH, 10L, null, 1, 4),
                new HistoryOperation(2, 0, OperationType.POP, null, 10L, 2, 3))));
        assertThrows(NullPointerException.class, () -> checker.isLinearizable(null));
    }

    @Test
    void acceptsTenCallsButRejectsAnUnboundedSearch() {
        List<HistoryOperation> history = new ArrayList<>();
        for (int i = 0; i < 10; i++) history.add(pop(i + 1, null, 2L * i + 1, 2L * i + 2));
        assertTrue(checker.isLinearizable(history));
        history.add(pop(11, null, 21, 22));
        assertThrows(IllegalArgumentException.class, () -> checker.isLinearizable(history));
    }

    @Test
    void realTreiberHistories() throws Exception {
        var recorder = new TreiberHistoryRecorder();
        ExecutorService workers = workers(3);
        int histories = 1000;
        int linearizable = 0;
        try {
            for (int iteration = 0; iteration < histories; iteration++) {
                long seed = 20261025L + iteration * 31L;
                var history = recorder.record(workers, 3, 2, seed);
                assertEquals(6, history.size());
                for (int thread = 0; thread < 3; thread++) {
                    int id = thread;
                    assertEquals(2L, history.stream().filter(op -> op.threadId() == id).count());
                }
                boolean accepted = checker.isLinearizable(history);
                assertTrue(accepted, () -> "seed=" + seed + ", history=" + history);
                linearizable++;
            }
        } finally {
            stop(workers);
        }
        long valid = examples().filter(Example::expected).count();
        long invalid = examples().filter(example -> !example.expected()).count();
        System.out.printf("""
                LLT-008.1 — Linearizability Checker
                Deterministic histories:
                  Valid histories accepted: %d
                  Invalid histories rejected: %d
                Treiber Stack: StampedTreiberStack (fresh nodes)
                  Threads: 3
                  Operations per history: 6
                  Histories checked: %d
                  Linearizable: %d
                  Non-linearizable: %d
                Checker:
                  Backtracking implemented: yes
                  Real-time order preserved: yes
                  Sequential reference model: yes
                """, valid, invalid, histories, linearizable, histories - linearizable);
    }

    @Test
    void recorderAlsoSupportsTwoThreadsAndTenCallHistories() throws Exception {
        var recorder = new TreiberHistoryRecorder();
        ExecutorService workers = workers(2);
        try {
            for (int i = 0; i < 20; i++) {
                var history = recorder.record(workers, 2, 5, 42L + i);
                assertEquals(10, history.size());
                assertTrue(checker.isLinearizable(history), history::toString);
            }
            assertThrows(IllegalArgumentException.class, () -> recorder.record(workers, 1, 2, 0));
            assertThrows(IllegalArgumentException.class, () -> recorder.record(workers, 3, 4, 0));
        } finally {
            stop(workers);
        }
    }

    private static ExecutorService workers(int count) {
        return Executors.newFixedThreadPool(count, runnable -> {
            Thread worker = new Thread(runnable, "treiber-history-worker");
            worker.setDaemon(true); // A broken non-interruptible stack cannot hold the test JVM alive.
            return worker;
        });
    }

    private static void stop(ExecutorService workers) throws InterruptedException {
        workers.shutdownNow();
        assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS), "Recorder worker did not stop");
    }
}
