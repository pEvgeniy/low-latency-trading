package org.hft.experiments.topology;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TopologyComputeLabTest {
    @Test
    void durationIsValidatedBeforeWorkStarts() {
        assertEquals(5, TopologyComputeLab.parseSeconds(new String[0]));
        assertEquals(1, TopologyComputeLab.parseSeconds(new String[]{"1"}));
        for (String invalid : new String[]{"0", "-1", "bad", "2147483648"}) {
            assertThrows(IllegalArgumentException.class,
                    () -> TopologyComputeLab.main(new String[]{invalid}));
        }
        assertThrows(IllegalArgumentException.class,
                () -> TopologyComputeLab.main(new String[]{"1", "2"}));
    }
}
