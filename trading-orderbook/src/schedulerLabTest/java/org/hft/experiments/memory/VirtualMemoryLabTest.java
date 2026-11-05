package org.hft.experiments.memory;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VirtualMemoryLabTest {
    @Test
    void invalidCliFailsBeforeAllocationsOrLinuxAccess() {
        for (String[] args : new String[][]{{}, {"faults"}, {"bad", "1"},
                {"faults", "0"}, {"chase", "-1"}, {"chase", "bad"},
                {"faults", "2048"}, {"chase", "2097152"}, {"chase", "1", "2"}}) {
            assertThrows(IllegalArgumentException.class, () -> VirtualMemoryLab.main(args));
        }
        assertEquals(64 * 1024 * 1024, VirtualMemoryLab.checkedSize(64, 1024 * 1024));
    }

    @Test
    void procParserDistinguishesOwnFaultsFromChildFaultsAndHandlesComm() {
        assertArrayEquals(new long[]{12345678901L, 23}, VirtualMemoryLab.parseFaultCounters(
                "42 (java worker ) name) S 1 2 3 4 5 6 12345678901 999 23 888 0 0"));
        assertThrows(IllegalArgumentException.class, () -> VirtualMemoryLab.parseFaultCounters("bad"));
        assertThrows(IllegalArgumentException.class, () -> VirtualMemoryLab.parseFaultCounters("42 (java) S"));
    }

    @Test
    void seededChainVisitsEveryPageExactlyOnceAndReturnsToStart() {
        for (int pages : new int[]{1, 2, 17, 256, 4096, 16384}) {
            int[] order = VirtualMemoryLab.shuffledPages(pages);
            assertArrayEquals(order, VirtualMemoryLab.shuffledPages(pages));
            int[] data = VirtualMemoryLab.buildChain(order);
            boolean[] visited = new boolean[pages];
            int current = order[0];
            for (int i = 0; i < pages; i++) {
                assertTrue(current >= 0 && current < pages);
                assertFalse(visited[current]);
                visited[current] = true;
                current = data[current * VirtualMemoryLab.INTS_PER_PAGE];
            }
            assertEquals(order[0], current);
            for (boolean seen : visited) {
                assertTrue(seen);
            }
        }
    }
}
