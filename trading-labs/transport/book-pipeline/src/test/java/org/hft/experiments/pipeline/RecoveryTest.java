package org.hft.experiments.pipeline;

import org.hft.experiments.orderbook.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class RecoveryTest {
    private final List<L3Codec.Event> events = DeterministicFeed.events(10);

    private OrderBook direct(int through) {
        var book = new OrderBook();
        for (int i = 0; i < through; i++) book.apply(events.get(i).change());
        return book;
    }
    private RecoveringBook.Checkpoint checkpoint(int through) {
        return new RecoveringBook.Checkpoint(through, direct(through).snapshot(Integer.MAX_VALUE));
    }
    private RecoveringBook desynced() {
        var book = new RecoveringBook();
        for (var event : events) if (event.sequence() != 19) book.onLive(event);
        assertEquals(RecoveringBook.State.DESYNCED, book.view().state());
        assertEquals(18, book.view().lastApplied());
        assertEquals(direct(18).snapshot(Integer.MAX_VALUE), book.view().snapshot());
        return book;
    }
    private void replay(RecoveringBook book, int from, int through) {
        for (int i = from - 1; i < through; i++) book.onReplay(events.get(i));
    }
    private void assertDirect(RecoveringBook book, int through) {
        assertEquals(RecoveringBook.State.SYNCED, book.view().state());
        assertEquals(through, book.view().lastApplied());
        assertEquals(direct(through).snapshot(Integer.MAX_VALUE), book.view().snapshot());
        assertEquals(direct(through).checksum(), book.view().checksum());
    }

    @Test void middleGapFreezesActiveBookAndDuplicateReplayRecoversExactFullState() {
        var book = desynced();
        var frozen = book.view().snapshot();
        var cp = checkpoint(13); // inside a cycle, after same-price replace; nontrivial FIFO
        book.beginRecovery(cp, events.size());
        assertEquals(cp.snapshot(), book.recoverySnapshot());
        for (int i = 13; i < events.size(); i++) {
            book.onReplay(events.get(i));
            book.onReplay(events.get(i));
            assertEquals(frozen, book.view().snapshot());
        }
        assertTrue(book.completeRecovery());
        assertDirect(book, events.size());
        book.onLive(events.getLast());
        book.onLive(events.getFirst());
        assertDirect(book, events.size());
    }

    @Test void repeatedLiveExecuteIsIgnoredRatherThanSubtractingQuantityAgain() {
        var book = new RecoveringBook();
        for (int i = 0; i < 3; i++) book.onLive(events.get(i));
        var before = book.view();
        book.onLive(events.get(2));
        book.onLive(events.get(0));
        assertEquals(before, book.view());
        assertDirect(book, 3);
    }

    @Test void secondGapBlocksRecoveryUntilExplicitRestartAndNeverPublishesCandidate() {
        var book = desynced();
        var frozen = book.view().snapshot();
        book.beginRecovery(checkpoint(13), 80);
        book.onReplay(events.get(13)); // 14
        var candidate = book.recoverySnapshot();
        book.onReplay(events.get(15)); // missing 15
        assertEquals(RecoveringBook.State.RECOVERING, book.view().state());
        assertNotNull(book.view().issue());
        assertFalse(book.completeRecovery());
        replay(book, 15, 80); // even the late missing event cannot silently resume a broken attempt
        assertEquals(candidate, book.recoverySnapshot());
        assertEquals(frozen, book.view().snapshot());
        book.beginRecovery(checkpoint(13), 80);
        replay(book, 14, 80);
        assertTrue(book.completeRecovery());
        assertDirect(book, 80);
    }

    @Test void missingTailIsInvisibleUntilOrderedPublishedWatermarkThenRecovers() {
        var book = new RecoveringBook();
        for (int i = 0; i < 79; i++) book.onLive(events.get(i));
        assertDirect(book, 79); // there is no evidence that sequence 80 exists
        book.onPublishedWatermark(79);
        book.onPublishedWatermark(70); // late older watermark cannot rewind progress
        assertDirect(book, 79);
        book.onPublishedWatermark(80);
        assertEquals(RecoveringBook.State.DESYNCED, book.view().state());
        assertEquals(direct(79).snapshot(Integer.MAX_VALUE), book.view().snapshot());
        book.beginRecovery(checkpoint(77), 80);
        replay(book, 78, 80);
        assertTrue(book.completeRecovery());
        assertDirect(book, 80);
    }

    @Test void incompleteReplayCannotCompleteAndLowerRequestedTargetCannotHideKnownTail() {
        var book = desynced(); // observed sequence 80 despite gap at 19
        book.beginRecovery(checkpoint(13), 13);
        assertEquals(80, book.view().recoveryThrough());
        replay(book, 14, 79);
        assertFalse(book.completeRecovery());
        assertEquals(18, book.view().lastApplied());
        book.onReplay(events.getLast());
        assertTrue(book.completeRecovery());
        assertDirect(book, 80);
    }

    @Test void liveArrivalDuringRecoveryExtendsHorizonWithoutApplyingAndResumesAfterPromotion() {
        var book = desynced();
        book.beginRecovery(checkpoint(13), 80);
        replay(book, 14, 80);
        var next = new L3Codec.Event(81, new BookEvent.Add(1, Side.BUY, 100, 4));
        book.onLive(next); // not buffered or applied; replay must supply it again
        assertEquals(81, book.view().recoveryThrough());
        assertEquals(direct(80).snapshot(Integer.MAX_VALUE), book.recoverySnapshot());
        assertFalse(book.completeRecovery());
        book.onReplay(next);
        assertTrue(book.completeRecovery());
        book.onLive(next); // duplicate after promotion
        book.onLive(new L3Codec.Event(82, new BookEvent.Execute(1, 1)));
        var expected = direct(80);
        expected.apply(next.change()); expected.apply(new BookEvent.Execute(1, 1));
        assertEquals(82, book.view().lastApplied());
        assertEquals(expected.snapshot(Integer.MAX_VALUE), book.view().snapshot());
    }

    @Test void snapshotLoadPreservesBothSidesFifoAndRemainingAmountsAndSnapshotsStayDetached() {
        var custom = List.<BookEvent>of(new BookEvent.Add(1, Side.BUY, 100, 10),
                new BookEvent.Add(2, Side.BUY, 100, 20), new BookEvent.Add(3, Side.SELL, 101, 30),
                new BookEvent.Execute(1, 2), new BookEvent.CancelPartial(2, 3));
        var source = new OrderBook(); custom.forEach(source::apply);
        var cp = new RecoveringBook.Checkpoint(5, source.snapshot(Integer.MAX_VALUE));
        var book = new RecoveringBook();
        book.beginRecovery(cp, 6);
        assertEquals(List.of(new Order(1, Side.BUY, 100, 8), new Order(2, Side.BUY, 100, 17)),
                book.recoverySnapshot().bids().getFirst().orders());
        book.onReplay(new L3Codec.Event(6, new BookEvent.Replace(1, 4, 100, 9)));
        source.apply(new BookEvent.Replace(1, 4, 100, 9));
        assertTrue(book.completeRecovery());
        assertEquals(source.snapshot(Integer.MAX_VALUE), book.view().snapshot());
        assertEquals(List.of(new Order(2, Side.BUY, 100, 17), new Order(4, Side.BUY, 100, 9)),
                book.view().snapshot().bids().getFirst().orders());
        assertEquals(8, cp.snapshot().bids().getFirst().orders().getFirst().remainingQuantity());
        assertThrows(UnsupportedOperationException.class, () -> cp.snapshot().bids().clear());
    }

    @Test void invalidSnapshotCannotChangeActiveStateOrReplaceExistingCandidate() {
        var book = desynced();
        book.beginRecovery(checkpoint(13), 80);
        book.onReplay(events.get(13));
        var before = book.view(); var candidate = book.recoverySnapshot();
        Order order = new Order(50, Side.BUY, 100, 7);
        var validLevel = new BookSnapshot.Level(100, 7, List.of(order));
        var invalid = List.of(
                new BookSnapshot(List.of(new BookSnapshot.Level(100, 8, List.of(order))), List.of()),
                new BookSnapshot(List.of(new BookSnapshot.Level(99, 7, List.of(order))), List.of()),
                new BookSnapshot(List.of(), List.of(validLevel)),
                new BookSnapshot(List.of(validLevel, validLevel), List.of()),
                new BookSnapshot(List.of(new BookSnapshot.Level(100, 0, List.of())), List.of()),
                new BookSnapshot(List.of(validLevel, new BookSnapshot.Level(101, 1,
                        List.of(new Order(51, Side.BUY, 101, 1)))), List.of()),
                new BookSnapshot(List.of(new BookSnapshot.Level(100, 1,
                        List.of(new Order(50, Side.BUY, 100, Long.MAX_VALUE), new Order(51, Side.BUY, 100, 1)))), List.of())
        );
        for (var snapshot : invalid) {
            assertThrows(RuntimeException.class, () -> book.beginRecovery(new RecoveringBook.Checkpoint(13, snapshot), 80));
            assertEquals(before, book.view()); assertEquals(candidate, book.recoverySnapshot());
        }
        assertThrows(IllegalArgumentException.class, () -> book.beginRecovery(checkpoint(13), 12));
        assertThrows(IllegalArgumentException.class, () -> book.beginRecovery(
                new RecoveringBook.Checkpoint(0, new BookSnapshot(List.of(validLevel), List.of())), 80));
        assertEquals(before, book.view()); assertEquals(candidate, book.recoverySnapshot());
    }

    @Test void invalidReplayOperationFreezesCandidateAndKeepsStateRecovering() {
        var book = desynced();
        book.beginRecovery(checkpoint(13), 80);
        var candidate = book.recoverySnapshot();
        var active = book.view().snapshot();
        book.onReplay(new L3Codec.Event(14, new BookEvent.Execute(99999, 1)));
        assertEquals(RecoveringBook.State.RECOVERING, book.view().state());
        assertEquals(13, book.view().recoveryLastApplied());
        assertEquals(candidate, book.recoverySnapshot());
        assertEquals(active, book.view().snapshot());
        assertFalse(book.completeRecovery());
    }

    @Test void zeroSnapshotWorksAndSequenceBoundsDoNotOverflow() {
        var book = new RecoveringBook();
        assertFalse(book.completeRecovery());
        assertThrows(IllegalStateException.class, book::recoverySnapshot);
        assertThrows(IllegalStateException.class, () -> book.onReplay(events.getFirst()));
        var empty = new BookSnapshot(List.of(), List.of());
        assertThrows(IllegalArgumentException.class, () -> new RecoveringBook.Checkpoint(-1, empty));
        assertThrows(IllegalArgumentException.class, () -> new RecoveringBook.Checkpoint(Long.MAX_VALUE, empty));
        assertThrows(IllegalArgumentException.class, () -> book.onPublishedWatermark(-1));
        assertThrows(IllegalArgumentException.class, () -> book.onLive(new L3Codec.Event(0, events.getFirst().change())));
        book.beginRecovery(new RecoveringBook.Checkpoint(0, empty), 80);
        replay(book, 1, 80);
        assertTrue(book.completeRecovery());
        assertDirect(book, 80);
        book.beginRecovery(new RecoveringBook.Checkpoint(Long.MAX_VALUE - 1, book.view().snapshot()), Long.MAX_VALUE - 1);
        assertTrue(book.completeRecovery());
        assertThrows(IllegalArgumentException.class,
                () -> book.onLive(new L3Codec.Event(Long.MAX_VALUE, events.getFirst().change())));
        assertEquals(Long.MAX_VALUE - 1, book.view().lastApplied());
    }

    @Test void transportCallbackLossRecoverySmokeMatchesDirectReplay() throws Exception {
        var result = RecoverySmoke.run();
        assertEquals(800, result.callbacks());
        assertTrue(result.secondGapBlocked()); assertTrue(result.tailInvisibleWithoutWatermark());
        assertEquals(directSmokeChecksum(), result.checksum());
    }
    private String directSmokeChecksum() {
        var book = new OrderBook();
        DeterministicFeed.events(100).forEach(event -> book.apply(event.change()));
        return book.checksum();
    }

    @Test void twoIndependentApplicationsReceiveFullFieldsOverIpcAndFailureStopsPeers() throws Exception {
        var first = new ArrayList<L3Codec.Event>(); var second = new ArrayList<L3Codec.Event>();
        assertEquals(List.of(80, 80), SbeReplaySmoke.deliver("aeron:ipc", false, events,
                List.of(first::add, second::add), Duration.ofSeconds(10)));
        assertEquals(events, first); assertEquals(events, second);
        assertThrows(IllegalStateException.class, () -> SbeReplaySmoke.deliver("aeron:ipc", false, events,
                List.of(event -> { throw new IllegalArgumentException("Injected application failure"); }, event -> { }),
                Duration.ofSeconds(10)));
        assertTrue(Thread.getAllStackTraces().keySet().stream()
                .noneMatch(thread -> thread.isAlive() && thread.getName().startsWith("SbeSmokeSubscriber")));
    }
}
