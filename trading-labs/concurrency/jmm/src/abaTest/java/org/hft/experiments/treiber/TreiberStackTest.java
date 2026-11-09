package org.hft.experiments.treiber;

import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TreiberStackTest {
    @RepeatedTest(10)
    void staleReferenceCasResurrectsNodeOwnedBySecondActor() throws InterruptedException {
        var result = TreiberAbaExperiment.unsafe();
        assertTrue(result.staleCasSucceeded());
        assertFalse(result.abaDetected());
        assertTrue(result.stackCorrupted());
        assertTrue(result.removedNodeResurrected());
        assertEquals(List.of("B", "C"), result.remaining());
        assertEquals(List.of(true), result.casOutcomes());
        assertEquals("A", result.firstPopped());
    }

    @RepeatedTest(10)
    void stampedPopRejectsOldPairAndRetriesWithCurrentSuccessor() throws InterruptedException {
        var result = TreiberAbaExperiment.stamped();
        assertFalse(result.staleCasSucceeded());
        assertTrue(result.abaDetected());
        assertFalse(result.stackCorrupted());
        assertFalse(result.removedNodeResurrected());
        assertEquals(List.of("C"), result.remaining());
        assertEquals(List.of(false, true), result.casOutcomes());
        assertEquals(List.of(3, 6), result.attemptedStamps());
        assertEquals("A", result.firstPopped());
    }

    @Test
    void unsafeStackSupportsEmptyLifoAndDetachedNodeReuseWithoutInterleaving() {
        var stack = new UnsafeTreiberStack();
        Node a = new Node("A");
        Node b = new Node("B");
        assertNull(stack.pop());
        assertThrows(NullPointerException.class, () -> stack.push(null));
        stack.push(b);
        stack.push(a);
        assertEquals(List.of(a, b), TreiberAbaExperiment.chain(stack.head()));
        assertSame(a, stack.pop());
        assertSame(b, stack.pop());
        assertNull(stack.pop());
        stack.push(a);
        assertEquals(List.of(a), TreiberAbaExperiment.chain(stack.head()));
        assertSame(a, stack.pop());
        assertNull(stack.pop());
    }

    @Test
    void stampedHeadAdvancesExactlyOncePerSuccessfulChangeIncludingNullTransitions() {
        var stack = new StampedTreiberStack();
        Node a = new Node("A");
        Node b = new Node("B");
        assertEquals(new StampedTreiberStack.Head(null, 0), stack.head());
        assertNull(stack.pop());
        assertThrows(NullPointerException.class, () -> stack.push(null));
        assertEquals(new StampedTreiberStack.Head(null, 0), stack.head());
        stack.push(b);
        assertEquals(new StampedTreiberStack.Head(b, 1), stack.head());
        stack.push(a);
        assertEquals(new StampedTreiberStack.Head(a, 2), stack.head());
        assertSame(a, stack.pop());
        assertEquals(new StampedTreiberStack.Head(b, 3), stack.head());
        assertSame(b, stack.pop());
        assertEquals(new StampedTreiberStack.Head(null, 4), stack.head());
        assertNull(stack.pop());
        assertEquals(new StampedTreiberStack.Head(null, 4), stack.head());
        stack.push(a);
        assertEquals(new StampedTreiberStack.Head(a, 5), stack.head());
        assertEquals(List.of(a), TreiberAbaExperiment.chain(stack.head().node()));
        assertSame(a, stack.pop());
        assertEquals(new StampedTreiberStack.Head(null, 6), stack.head());
    }
}
