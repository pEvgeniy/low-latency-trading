package org.hft.experiments.itch;

import java.util.OptionalLong;

/**
 * One explicitly configured session/epoch. All sequence longs are UNSIGNED wire bits.
 * Observation records the published horizon; only successfully applied contiguous messages
 * advance expectedSequence. Single owner, no automatic session reset or unsigned wrap.
 */
public final class SessionSequenceTracker {
    public enum Disposition {IN_ORDER, OVERLAP, DUPLICATE, GAP, HEARTBEAT, END_OF_SESSION}

    private final String session;
    private final long firstSequence;
    private long expectedSequence;
    private long knownNext;
    private OptionalLong endNext = OptionalLong.empty();

    public SessionSequenceTracker(String session, long firstSequence) {
        MoldUdp64Decoder.requireSession(session);
        this.session = session;
        this.firstSequence = firstSequence;
        expectedSequence = knownNext = firstSequence;
    }

    private SessionSequenceTracker(SessionSequenceTracker original) {
        session = original.session;
        firstSequence = original.firstSequence;
        expectedSequence = original.expectedSequence;
        knownNext = original.knownNext;
        endNext = original.endNext;
    }

    SessionSequenceTracker copy() {
        return new SessionSequenceTracker(this);
    }

    public String session() {
        return session;
    }

    public long firstSequence() {
        return firstSequence;
    }

    public long expectedSequence() {
        return expectedSequence;
    }

    public long knownNext() {
        return knownNext;
    }

    public OptionalLong endNext() {
        return endNext;
    }

    public boolean hasGap() {
        return compare(expectedSequence, knownNext) < 0;
    }

    public boolean ended() {
        return endNext.isPresent() && expectedSequence == endNext.getAsLong();
    }

    /**
     * Validation finishes before changing the transport horizon. Does not acknowledge messages.
     */
    public Disposition observe(MoldUdp64Decoder.Packet packet) {
        if (!session.equals(packet.session())) throw new IllegalArgumentException("MoldUDP64 session mismatch");
        if (packet.count() < 0 || packet.count() > MoldUdp64Decoder.END_OF_SESSION
                || packet.messages().size() != (packet.endOfSession() ? 0 : packet.count())) {
            throw new IllegalArgumentException("inconsistent packet count");
        }
        long next = add(packet.firstSequence(), packet.endOfSession() ? 0 : packet.count());
        if (endNext.isPresent() && (compare(next, endNext.getAsLong()) > 0
                || (packet.endOfSession() && next != endNext.getAsLong()))) {
            throw new IllegalArgumentException("packet exceeds/conflicts with end of session");
        }
        if (packet.endOfSession() && compare(next, knownNext) < 0) {
            throw new IllegalArgumentException("end of session precedes observed messages");
        }
        Disposition disposition = getDisposition(packet, next);
        if (compare(next, knownNext) > 0) knownNext = next;
        if (packet.endOfSession()) endNext = OptionalLong.of(next);
        return disposition;
    }

    private Disposition getDisposition(MoldUdp64Decoder.Packet packet, long next) {
        Disposition disposition;
        if (packet.endOfSession()) disposition = Disposition.END_OF_SESSION;
        else if (packet.heartbeat()) disposition = Disposition.HEARTBEAT;
        else if (compare(next, expectedSequence) <= 0) disposition = Disposition.DUPLICATE;
        else if (compare(packet.firstSequence(), expectedSequence) > 0) disposition = Disposition.GAP;
        else if (packet.firstSequence() == expectedSequence) disposition = Disposition.IN_ORDER;
        else disposition = Disposition.OVERLAP;
        return disposition;
    }

    /**
     * Called by the replay owner only after the corresponding contiguous batch has succeeded.
     */
    void advanceTo(long next) {
        if (compare(next, expectedSequence) < 0 || compare(next, knownNext) > 0) {
            throw new IllegalArgumentException("acknowledgement outside observed range");
        }
        expectedSequence = next;
    }

    static long add(long sequence, int count) {
        if (count < 0) throw new IllegalArgumentException("negative sequence increment");
        long next = sequence + count;
        if (compare(next, sequence) < 0) throw new IllegalArgumentException("unsigned sequence exhausted");
        return next;
    }

    static int compare(long left, long right) {
        return Long.compareUnsigned(left, right);
    }
}
