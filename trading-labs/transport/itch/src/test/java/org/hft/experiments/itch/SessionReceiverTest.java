package org.hft.experiments.itch;

import org.hft.experiments.orderbook.L2Projection;
import org.hft.experiments.orderbook.Order;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.hft.experiments.itch.Fixtures.SESSION;
import static org.hft.experiments.itch.Fixtures.TARGET;
import static org.hft.experiments.itch.Fixtures.add;
import static org.hft.experiments.itch.Fixtures.cancel;
import static org.hft.experiments.itch.Fixtures.delete;
import static org.hft.experiments.itch.Fixtures.end;
import static org.hft.experiments.itch.Fixtures.execute;
import static org.hft.experiments.itch.Fixtures.heartbeat;
import static org.hft.experiments.itch.Fixtures.p1;
import static org.hft.experiments.itch.Fixtures.p2;
import static org.hft.experiments.itch.Fixtures.p3;
import static org.hft.experiments.itch.Fixtures.packet;
import static org.hft.experiments.itch.Fixtures.receiver;
import static org.hft.experiments.itch.Fixtures.replace;
import static org.hft.experiments.itch.Fixtures.systemEvent;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionReceiverTest {
    private static final String NEXT = "TEST000002";
    private static final ItchSessionReceiver.Session CONFIG = new ItchSessionReceiver.Session(SESSION, TARGET, 1);

    /**
     * Snapshot source is a full replay prefix, not a precomputed expected book.
     */
    private static final class MockSnapshotSource {
        private final byte[][] stream;

        MockSnapshotSource(byte[][] stream) {
            this.stream = stream;
        }

        ItchSessionReceiver.BootstrapSnapshot load(int applied) {
            var replay = receiver(1000, 100000);
            replay.onMulticast(packet(1, Arrays.copyOf(stream, applied)));
            return new ItchSessionReceiver.BootstrapSnapshot(SESSION, TARGET, 1, applied + 1,
                    replay.view().l3());
        }
    }

    private static byte[][] stream() {
        var messages = new byte[1000][];
        for (int cycle = 0; cycle < 100; cycle++) {
            long id = cycle * 10L + 1;
            byte[][] block = {add(id, 'B', 100, 60), add(id + 1, 'B', 100, 40),
                    add(id + 2, 'S', 101, 30), execute(id, 10), cancel(id + 1, 5),
                    replace(id, id + 3, 100, 25), delete(id + 2),
                    add(id + 4, 'S', 102, 50), execute(id + 3, 5), add(id + 5, 'B', 100, 10)};
            System.arraycopy(block, 0, messages, cycle * 10, 10);
        }
        return messages;
    }

    private static ItchSessionReceiver joining(int count, long bytes) {
        return new ItchSessionReceiver(CONFIG, 401, count, bytes);
    }

    private static void assertSameBook(ItchFeedHandler.View expected, ItchSessionReceiver actual) {
        var view = actual.view().active().orElseThrow();
        assertEquals(expected.l3(), view.l3()); // Includes every order, quantity and FIFO position.
        assertEquals(expected.l2(), view.l2());
        assertEquals(expected.expectedSequence(), view.expectedSequence());
    }

    @Test
    void lateJoinBuffers401Through1000AndSkipsSnapshotPrefixExactly() {
        var stream = stream();
        var direct = receiver(1000, 100000);
        direct.onMulticast(packet(1, stream));
        var join = joining(600, 30000);
        join.onFeed(ItchSessionReceiver.Feed.A, packet(401, Arrays.copyOfRange(stream, 400, 1000)));
        assertEquals(600, join.view().bootstrapMessages());
        assertFalse(join.view().tradingReady());
        assertTrue(join.view().active().isEmpty());
        var snapshot = new MockSnapshotSource(stream).load(600);
        assertEquals(601, snapshot.nextLiveSequence());
        join.installSnapshot(snapshot);
        assertSameBook(direct.view(), join);
        assertTrue(join.view().tradingReady());
        assertEquals(0, join.view().bootstrapMessages());
        assertEquals(0, join.view().bootstrapBytes());
        assertEquals(new L2Projection(direct.view().l3()).quantityAhead(996),
                new L2Projection(join.view().active().orElseThrow().l3()).quantityAhead(996));
        // A late duplicate from B must neither add nor execute again.
        join.onFeed(ItchSessionReceiver.Feed.B, packet(599, Arrays.copyOfRange(stream, 598, 610)));
        assertSameBook(direct.view(), join);
    }

    @Test
    void snapshotCanCommitAt601BeforeRemainingLiveEventsArrive() {
        var stream = stream();
        var join = joining(200, 10000);
        join.onFeed(ItchSessionReceiver.Feed.A, packet(401, Arrays.copyOfRange(stream, 400, 600)));
        join.installSnapshot(new MockSnapshotSource(stream).load(600));
        assertEquals(601, join.view().active().orElseThrow().expectedSequence());
        join.onFeed(ItchSessionReceiver.Feed.B, packet(601, Arrays.copyOfRange(stream, 600, 1000)));
        var direct = receiver();
        direct.onMulticast(packet(1, stream));
        assertSameBook(direct.view(), join);
    }

    private static ItchSessionReceiver live(long first) {
        var receiver = new ItchSessionReceiver(CONFIG, first, 1000, 100000);
        receiver.installSnapshot(new ItchSessionReceiver.BootstrapSnapshot(SESSION, TARGET, 1, first,
                Fixtures.receiver().view().l3()));
        return receiver;
    }

    @Test
    void twoFeedsArbitrateLostDelayedDuplicateAndOverlappingPackets() {
        byte[][] events = {add(1, 'B', 100, 60), add(2, 'B', 100, 40), execute(1, 10),
                replace(1, 3, 100, 25), cancel(2, 5)};
        var joined = live(100);
        joined.onFeed(ItchSessionReceiver.Feed.A, packet(100, events[0]));
        joined.onFeed(ItchSessionReceiver.Feed.B, packet(100, events[0]));
        joined.onFeed(ItchSessionReceiver.Feed.A, packet(102, events[2]));
        assertEquals(ItchSessionReceiver.State.RECOVERING, joined.view().state());
        assertFalse(joined.view().tradingReady());
        assertEquals(101, joined.reRequest().orElseThrow().firstSequence());
        joined.onFeed(ItchSessionReceiver.Feed.B, packet(101, events[1], events[2]));
        joined.onFeed(ItchSessionReceiver.Feed.A, packet(103, events[3]));
        joined.onFeed(ItchSessionReceiver.Feed.B, packet(104, events[4]));
        joined.onFeed(ItchSessionReceiver.Feed.B, packet(102, events[2], events[3], events[4]));
        joined.onFeed(ItchSessionReceiver.Feed.A, packet(104, events[4]));
        var direct = new ItchFeedHandler(SESSION, 100, TARGET, 1, 20, 10000);
        direct.onMulticast(packet(100, events));
        assertSameBook(direct.view(), joined);
        assertEquals(List.of(2L, 3L), joined.view().active().orElseThrow().l3().bids().getFirst()
                .orders().stream().map(Order::orderId).toList());
    }

    @Test
    void conflictingPayloadFailsClosedWhetherBufferedOrAlreadyApplied() {
        for (long sequence : List.of(1L, 2L)) {
            var receiver = live(1);
            receiver.onFeed(ItchSessionReceiver.Feed.A, packet(sequence, add(1, 'B', 100, 60)));
            var active = receiver.view().active();
            assertThrows(IllegalArgumentException.class, () -> receiver.onFeed(ItchSessionReceiver.Feed.B,
                    packet(sequence, add(1, 'B', 100, 61))));
            assertEquals(active, receiver.view().active());
            assertEquals(ItchSessionReceiver.State.FAILED, receiver.view().state());
            assertFalse(receiver.view().tradingReady());
        }
    }

    @Test
    void mismatchRejectedByDefaultAndEquivalentFeedSessionsMustBeConfigured() {
        var receiver = live(1);
        var before = receiver.view();
        assertThrows(IllegalArgumentException.class, () -> receiver.onFeed(ItchSessionReceiver.Feed.B,
                packet(NEXT, 1, add(1, 'B', 100, 1))));
        assertEquals(before, receiver.view());
        var equivalent = new ItchSessionReceiver(new ItchSessionReceiver.Session(SESSION, TARGET, 1,
                Map.of(ItchSessionReceiver.Feed.A, SESSION, ItchSessionReceiver.Feed.B, NEXT)), 1, 10, 10000);
        equivalent.onFeed(ItchSessionReceiver.Feed.B, packet(NEXT, 1, add(1, 'B', 100, 1)));
        equivalent.onFeed(ItchSessionReceiver.Feed.A, packet(1, add(1, 'B', 100, 1)));
        equivalent.installSnapshot(new MockSnapshotSource(new byte[0][]).load(0));
        assertEquals(2, equivalent.view().active().orElseThrow().expectedSequence());
        assertEquals(1, equivalent.view().active().orElseThrow().l2().bids().getFirst().totalQuantity());
    }

    @Test
    void sessionRolloverRequiresBootstrapAndReplacesSessionInstrumentMapping() {
        var receiver = live(1);
        receiver.onFeed(ItchSessionReceiver.Feed.A, packet(1, stream()));
        assertThrows(IllegalStateException.class, () -> receiver.beginSession(
                new ItchSessionReceiver.Session(NEXT, 8, 10), 1));
        receiver.onFeed(ItchSessionReceiver.Feed.A, end(1001));
        assertEquals(ItchSessionReceiver.State.ENDED, receiver.view().state());
        assertFalse(receiver.view().tradingReady());
        receiver.onFeed(ItchSessionReceiver.Feed.B, packet(999, Arrays.copyOfRange(stream(), 998, 1000)));
        assertEquals(ItchSessionReceiver.State.ENDED, receiver.view().state());
        var old = receiver.view().active();
        assertThrows(IllegalArgumentException.class, () -> receiver.onFeed(ItchSessionReceiver.Feed.A,
                packet(NEXT, 1, systemEvent())));
        receiver.beginSession(new ItchSessionReceiver.Session(NEXT, 8, 10), 1);
        assertEquals(old, receiver.view().active());
        assertFalse(receiver.view().tradingReady());
        var beforeLate = receiver.view();
        assertThrows(IllegalArgumentException.class, () -> receiver.onFeed(ItchSessionReceiver.Feed.B, packet(1, stream())));
        assertEquals(beforeLate, receiver.view());
        receiver.onFeed(ItchSessionReceiver.Feed.A, packet(NEXT, 1,
                add(1, 'B', 100, 99), add('A', 8, 1, 'S', 1030, 20)));
        receiver.installSnapshot(new ItchSessionReceiver.BootstrapSnapshot(NEXT, 8, 10, 1,
                Fixtures.receiver().view().l3()));
        assertEquals(3, receiver.view().active().orElseThrow().expectedSequence());
        assertTrue(receiver.view().active().orElseThrow().l3().bids().isEmpty());
        assertEquals(103, receiver.view().active().orElseThrow().l3().asks().getFirst().priceTicks());
        assertTrue(receiver.view().tradingReady());
        var newActive = receiver.view();
        assertThrows(IllegalArgumentException.class, () -> receiver.onFeed(ItchSessionReceiver.Feed.A, packet(1, systemEvent())));
        assertEquals(newActive, receiver.view());
    }

    @Test
    void eosWithOpenGapStaysUnusableUntilExistingRecoveryClosesIt() {
        var receiver = live(1);
        receiver.onFeed(ItchSessionReceiver.Feed.A, p1());
        receiver.onFeed(ItchSessionReceiver.Feed.B, p3());
        receiver.onFeed(ItchSessionReceiver.Feed.A, end(6));
        assertEquals(ItchSessionReceiver.State.RECOVERING, receiver.view().state());
        assertFalse(receiver.view().tradingReady());
        assertThrows(IllegalStateException.class, () -> receiver.beginSession(new ItchSessionReceiver.Session(NEXT, 8, 1), 1));
        receiver.onFeed(ItchSessionReceiver.Feed.B, p2());
        assertEquals(ItchSessionReceiver.State.ENDED, receiver.view().state());
        assertFalse(receiver.view().tradingReady());
        assertTrue(receiver.reRequest().isEmpty());
    }

    @Test
    void bootstrapOverflowByCountOrBytesNeverPublishesCandidate() {
        for (var receiver : List.of(joining(1, 10000), joining(10, 35))) {
            assertThrows(IllegalArgumentException.class, () -> receiver.onFeed(ItchSessionReceiver.Feed.A,
                    packet(401, add(1, 'B', 100, 10), add(2, 'B', 100, 10))));
            assertEquals(ItchSessionReceiver.State.FAILED, receiver.view().state());
            assertTrue(receiver.view().active().isEmpty());
            assertFalse(receiver.view().tradingReady());
        }
    }

    @Test
    void bootstrapDuplicateDoesNotConsumeCapacityOrAllowPayloadConflict() {
        var receiver = joining(1, 36);
        receiver.onFeed(ItchSessionReceiver.Feed.A, packet(401, add(1, 'B', 100, 10)));
        receiver.onFeed(ItchSessionReceiver.Feed.B, packet(401, add(1, 'B', 100, 10)));
        assertEquals(1, receiver.view().bootstrapMessages());
        assertEquals(36, receiver.view().bootstrapBytes());
        assertThrows(IllegalArgumentException.class, () -> receiver.onFeed(ItchSessionReceiver.Feed.B,
                packet(401, add(1, 'B', 100, 11))));
        assertFalse(receiver.view().tradingReady());
    }

    @Test
    void missing601OrMissingTailAfterSnapshotFailsWithoutPublishingPartialState() {
        for (boolean tail : List.of(false, true)) {
            var stream = stream();
            var receiver = joining(1000, 100000);
            receiver.onFeed(ItchSessionReceiver.Feed.A, packet(401, Arrays.copyOfRange(stream, 400, 600)));
            receiver.onFeed(ItchSessionReceiver.Feed.B, tail ? heartbeat(602)
                    : packet(602, stream[601]));
            assertThrows(IllegalArgumentException.class,
                    () -> receiver.installSnapshot(new MockSnapshotSource(stream).load(600)));
            assertTrue(receiver.view().active().isEmpty());
            assertFalse(receiver.view().tradingReady());
            assertEquals(ItchSessionReceiver.State.FAILED, receiver.view().state());
        }
    }

    @Test
    void incompatibleSnapshotNeverReplacesPreviouslyActiveBook() {
        for (int mismatch = 0; mismatch < 3; mismatch++) {
            var receiver = live(1);
            receiver.onFeed(ItchSessionReceiver.Feed.A, p1());
            receiver.onFeed(ItchSessionReceiver.Feed.A, end(3));
            var active = receiver.view().active();
            receiver.beginSession(new ItchSessionReceiver.Session(NEXT, 8, 10), 1);
            var bad = new ItchSessionReceiver.BootstrapSnapshot(mismatch == 0 ? SESSION : NEXT,
                    mismatch == 1 ? TARGET : 8, mismatch == 2 ? 1 : 10, 1, active.orElseThrow().l3());
            assertThrows(IllegalArgumentException.class, () -> receiver.installSnapshot(bad));
            assertEquals(active, receiver.view().active());
            assertFalse(receiver.view().tradingReady());
        }
    }

    @Test
    void invalidPostSnapshotEventCannotPublishPartiallyRebuiltBook() {
        var receiver = joining(10, 10000);
        receiver.onFeed(ItchSessionReceiver.Feed.A, packet(601, add(9000, 'B', 100, 10), delete(99999)));
        assertThrows(java.util.NoSuchElementException.class,
                () -> receiver.installSnapshot(new MockSnapshotSource(stream()).load(600)));
        assertTrue(receiver.view().active().isEmpty());
        assertFalse(receiver.view().tradingReady());
    }

    @Test
    void eosDuringBootstrapCommitsOnlyTheCompleteSession() {
        var stream = stream();
        var receiver = joining(600, 100000);
        receiver.onFeed(ItchSessionReceiver.Feed.A, packet(401, Arrays.copyOfRange(stream, 400, 1000)));
        receiver.onFeed(ItchSessionReceiver.Feed.B, end(1001));
        receiver.installSnapshot(new MockSnapshotSource(stream).load(600));
        var direct = Fixtures.receiver();
        direct.onMulticast(packet(1, stream));
        assertSameBook(direct.view(), receiver);
        assertEquals(ItchSessionReceiver.State.ENDED, receiver.view().state());
        assertFalse(receiver.view().tradingReady());
        var active = receiver.view().active();
        assertThrows(IllegalArgumentException.class, () -> receiver.onFeed(ItchSessionReceiver.Feed.A,
                packet(1001, add(2000, 'B', 100, 1))));
        assertEquals(active, receiver.view().active());
        assertFalse(receiver.view().tradingReady());
    }

    @Test
    void overflowDuringNewBootstrapPreservesOldActiveBook() {
        var receiver = new ItchSessionReceiver(CONFIG, 1, 1, 10000);
        receiver.installSnapshot(new MockSnapshotSource(new byte[0][]).load(0));
        receiver.onFeed(ItchSessionReceiver.Feed.A, p1());
        receiver.onFeed(ItchSessionReceiver.Feed.A, end(3));
        var active = receiver.view().active();
        receiver.beginSession(new ItchSessionReceiver.Session(NEXT, 8, 1), 1);
        assertThrows(IllegalArgumentException.class, () -> receiver.onFeed(ItchSessionReceiver.Feed.B,
                packet(NEXT, 1, systemEvent(), systemEvent())));
        assertEquals(active, receiver.view().active());
        assertFalse(receiver.view().tradingReady());
    }

    @Test
    void inconsistentSnapshotAggregatesAreRejectedBeforeCommit() {
        var receiver = new ItchSessionReceiver(CONFIG, 1, 10, 10000);
        var source = new MockSnapshotSource(new byte[][]{add(1, 'B', 100, 10)}).load(1);
        var level = source.l3().bids().getFirst();
        var corrupt = new org.hft.experiments.orderbook.BookSnapshot(List.of(new org.hft.experiments.orderbook.BookSnapshot.Level(
                level.priceTicks(), 999, level.orders())), List.of());
        assertThrows(IllegalArgumentException.class, () -> receiver.installSnapshot(
                new ItchSessionReceiver.BootstrapSnapshot(SESSION, TARGET, 1, 2, corrupt)));
        assertTrue(receiver.view().active().isEmpty());
        assertEquals(ItchSessionReceiver.State.FAILED, receiver.view().state());
        assertFalse(receiver.view().tradingReady());
    }
}
