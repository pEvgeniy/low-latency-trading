package org.hft.experiments.itch;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.hft.experiments.itch.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class SessionSequenceTrackerTest {
    private final MoldUdp64Decoder decoder = new MoldUdp64Decoder();

    @Test void firstSequenceIsConfiguredAndObservationDoesNotAcknowledgeUnappliedMessages() {
        var tracker = new SessionSequenceTracker(SESSION, 3);
        assertEquals(SESSION, tracker.session());
        assertEquals(3, tracker.firstSequence());
        assertEquals(SessionSequenceTracker.Disposition.IN_ORDER, tracker.observe(decoder.decode(p2())));
        assertEquals(3, tracker.expectedSequence());
        assertEquals(5, tracker.knownNext());
        tracker.advanceTo(5);
        assertFalse(tracker.hasGap());
        assertEquals(SessionSequenceTracker.Disposition.DUPLICATE, tracker.observe(decoder.decode(p2())));
    }

    @Test void gapOverlapHeartbeatAndSessionMismatchHaveExplicitSemantics() {
        var tracker = new SessionSequenceTracker(SESSION, 3);
        assertEquals(SessionSequenceTracker.Disposition.GAP, tracker.observe(decoder.decode(p3())));
        assertTrue(tracker.hasGap());
        assertEquals(6, tracker.knownNext());
        assertEquals(SessionSequenceTracker.Disposition.OVERLAP,
                tracker.observe(decoder.decode(packet(2, systemEvent(), systemEvent()))));
        assertEquals(SessionSequenceTracker.Disposition.HEARTBEAT, tracker.observe(decoder.decode(heartbeat(2))));
        assertEquals(6, tracker.knownNext());
        assertThrows(IllegalArgumentException.class,
                () -> tracker.observe(decoder.decode(packet("OTHER00001", 3, systemEvent()))));
        assertEquals(3, tracker.expectedSequence());
        assertEquals(6, tracker.knownNext());
    }

    @Test void invalidCountEndHorizonAndAcknowledgementsAreRejectedBeforeMutation() {
        var tracker = new SessionSequenceTracker(SESSION, 1);
        assertThrows(IllegalArgumentException.class,
                () -> tracker.observe(new MoldUdp64Decoder.Packet(SESSION, 1, 1, List.of())));
        assertEquals(1, tracker.knownNext());
        tracker.observe(decoder.decode(heartbeat(6)));
        assertThrows(IllegalArgumentException.class, () -> tracker.observe(decoder.decode(end(5))));
        assertTrue(tracker.endNext().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> tracker.advanceTo(7));
        assertEquals(1, tracker.expectedSequence());
        tracker.observe(decoder.decode(end(6)));
        tracker.advanceTo(6);
        assertTrue(tracker.ended());
    }
}
