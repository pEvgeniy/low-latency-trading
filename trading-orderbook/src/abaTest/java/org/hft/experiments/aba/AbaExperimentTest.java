package org.hft.experiments.aba;

import org.junit.jupiter.api.RepeatedTest;

import static org.hft.experiments.aba.AbaExperiment.Value.A;
import static org.junit.jupiter.api.Assertions.assertEquals;

class AbaExperimentTest {
    @RepeatedTest(10)
    void integerCasSucceedsDespiteInterveningAba() throws InterruptedException {
        assertEquals(new AbaExperiment.IntegerResult(1, 1, true, 3), AbaExperiment.atomicInteger());
    }

    @RepeatedTest(10)
    void stampedCasRejectsOriginalPairEvenWhenSameReferenceReturns() throws InterruptedException {
        assertEquals(new AbaExperiment.StampedResult(A, 0, A, 2, false, A, 2),
                AbaExperiment.stampedReference());
    }
}
