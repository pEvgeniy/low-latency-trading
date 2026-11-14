package org.hft.experiments.jit;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class JitCompilationLabTest {
    @Test
    void sumsBothRulesAcrossCycleBoundaries() {
        for (int seed : new int[]{0, 17, 1023}) {
            for (int count : new int[]{0, 1, 255, 1023, 1024, 1025, 4097}) {
                long prices = 0;
                for (int i = 0; i < count; i++) prices += (seed + i) % 1024;
                assertEquals(prices + count, JitCompilationLab.hotLoop(
                        new JitCompilationLab.TightRule(), count, seed));
                assertEquals(prices + 7L * count, JitCompilationLab.hotLoop(
                        new JitCompilationLab.WideRule(), count, seed));
            }
        }
    }

    @Test
    void rejectsInvalidLoopInputs() {
        var rule = new JitCompilationLab.TightRule();
        assertThrows(NullPointerException.class, () -> JitCompilationLab.hotLoop(null, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> JitCompilationLab.hotLoop(rule, -1, 0));
        assertThrows(IllegalArgumentException.class, () -> JitCompilationLab.hotLoop(rule, 1, -1));
        assertThrows(IllegalArgumentException.class, () -> JitCompilationLab.hotLoop(rule, 1, 1024));
    }
}
