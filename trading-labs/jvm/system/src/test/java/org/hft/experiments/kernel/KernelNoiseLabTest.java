package org.hft.experiments.kernel;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class KernelNoiseLabTest {
    @Test
    void rejectsInvalidCliBeforeStartingWork() {
        for (String[] args : new String[][] {{}, {"compute"}, {"other", "1"},
                {"compute", "0"}, {"syscall", "-1"}, {"compute", "abc"},
                {"compute", "2147483648"}, {"syscall", "1", "extra"}}) {
            assertThrows(IllegalArgumentException.class, () -> KernelNoiseLab.main(args));
        }
    }

    @Test
    void acceptsBothModesAndPositiveIntDuration() {
        assertEquals(1, KernelNoiseLab.parseSeconds(new String[] {"compute", "1"}));
        assertEquals(Integer.MAX_VALUE,
                KernelNoiseLab.parseSeconds(new String[] {"syscall", "2147483647"}));
    }
}
