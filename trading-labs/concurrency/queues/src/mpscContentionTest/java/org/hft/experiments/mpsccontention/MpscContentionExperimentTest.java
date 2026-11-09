package org.hft.experiments.mpsccontention;

import org.hft.concurrent.MpscRingBuffer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Path;

import static org.hft.concurrent.MpscRingBuffer.PollResult.*;
import static org.junit.jupiter.api.Assertions.*;

class MpscContentionExperimentTest {
    @ParameterizedTest
    @ValueSource(ints = {1, 2, 4, 8})
    void validatesAllProducerConfigurations(int producers) throws Exception {
        var trial = MpscContentionExperiment.run(producers, 80_000);
        assertEquals(80_000, trial.consumed());
        assertTrue(trial.elapsedNanos() > 0);
        assertTrue(trial.millionMessagesPerSecond() > 0);
        assertTrue(trial.failedCas() >= 0);
        if (producers == 1) assertEquals(0, trial.failedCas());
        assertTrue(trial.full() >= 0);
        assertTrue(trial.pending() >= 0);
        assertTrue(trial.empty() >= 0);
        assertEquals(producers + 1, trial.allocatedBytes().length);
        for (long bytes : trial.allocatedBytes()) assertTrue(bytes >= 0);
    }

    @Test
    void countedOfferEncodesFullWithoutLosingUncontendedCasCount() {
        var buffer = new MpscRingBuffer(1);
        var target = new MpscRingBuffer.Message();
        assertEquals(0, buffer.offerCounted(10, 11));
        assertEquals(-1, buffer.offerCounted(20, 21));
        assertEquals(SUCCESS, buffer.poll(target));
        assertEquals(10, target.bid());
        assertEquals(11, target.ask());
        assertEquals(0, buffer.offerCounted(20, 21));
        assertEquals(SUCCESS, buffer.poll(target));
        assertEquals(20, target.bid());
        assertEquals(EMPTY, buffer.poll(target));
    }

    @Test
    void rejectsInvalidWorkloadBeforeStartingThreads() {
        assertThrows(IllegalArgumentException.class, () -> MpscContentionExperiment.run(0, 10));
        assertThrows(IllegalArgumentException.class, () -> MpscContentionExperiment.run(1, 0));
        assertThrows(IllegalArgumentException.class, () -> MpscContentionExperiment.run(3, 10));
    }

    @Test
    void cannotOverwriteAnExistingSuite(@TempDir Path existing) {
        assertThrows(FileAlreadyExistsException.class,
                () -> MpscContentionExperiment.main(new String[]{existing.toString()}));
    }
}
