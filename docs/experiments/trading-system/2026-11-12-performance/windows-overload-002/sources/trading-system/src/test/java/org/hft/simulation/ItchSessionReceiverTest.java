package org.hft.simulation;

import org.hft.marketdata.itch.ItchSessionReceiver;
import org.hft.orderbook.BookEvent;
import org.hft.orderbook.BookSnapshot;
import org.hft.orderbook.OrderBook;
import org.hft.orderbook.Side;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.List;

import static org.hft.marketdata.itch.ItchSessionReceiver.Feed.*;
import static org.hft.marketdata.itch.ItchSessionReceiver.State.*;
import static org.junit.jupiter.api.Assertions.*;

/** Session boundaries of the system receiver; uses system codecs and synthetic bytes only. */
class ItchSessionReceiverTest {
    private static final String SESSION = "SIM0000001";
    private static final String NEXT_SESSION = "SIM0000002";
    private static final BookSnapshot EMPTY = new BookSnapshot(List.of(), List.of());

    @Test
    void bootstrapReplaysOutOfOrderFeedsAndCountsDuplicatePayloadOnlyOnce() {
        var receiver = receiver(2, 72); // Two ITCH ADD payloads of 36 bytes each.
        var bid = new BookEvent.Add(1, Side.BUY, 9990, 10);
        var ask = new BookEvent.Add(2, Side.SELL, 10010, 20);
        receiver.onFeed(A, packet(SESSION, 2, ask));
        receiver.onFeed(B, packet(SESSION, 2, ask));
        receiver.onFeed(A, packet(SESSION, 1, bid));
        assertEquals(2, receiver.view().bootstrapMessages());
        assertEquals(72, receiver.view().bootstrapBytes());
        assertFalse(receiver.view().tradingReady());

        receiver.installSnapshot(snapshot(SESSION, 1));

        var expected = new OrderBook();
        expected.apply(bid);
        expected.apply(ask);
        assertEquals(expected.snapshot(Integer.MAX_VALUE), receiver.view().active().orElseThrow().l3());
        assertEquals(LIVE, receiver.view().state());
        assertEquals(0, receiver.view().bootstrapBytes());
        assertEquals(3, receiver.view().active().orElseThrow().expectedSequence());
    }

    @Test
    void conflictingFeedPayloadFailsClosedAndKeepsLastCommittedBook() {
        var receiver = liveReceiver();
        var packet = packet(SESSION, 1, new BookEvent.Add(1, Side.BUY, 9990, 10));
        receiver.onFeed(A, packet);
        var committed = receiver.view().active().orElseThrow().l3();
        receiver.onFeed(B, packet);
        assertEquals(committed, receiver.view().active().orElseThrow().l3());
        var afterDuplicate = receiver.view().active();

        var conflict = packet(SESSION, 1, new BookEvent.Add(1, Side.BUY, 9990, 11));
        assertThrows(IllegalArgumentException.class, () -> receiver.onFeed(B, conflict));

        assertEquals(FAILED, receiver.view().state());
        assertFalse(receiver.view().tradingReady());
        assertEquals(afterDuplicate, receiver.view().active());
        assertThrows(IllegalStateException.class, () -> receiver.onFeed(A, packet));
    }

    @Test
    void foreignSessionAndMalformedFramingDoNotFailCurrentEpoch() {
        var receiver = liveReceiver();
        var before = receiver.view();
        var foreign = packet(NEXT_SESSION, 1, new BookEvent.Add(1, Side.BUY, 9990, 10));

        assertThrows(IllegalArgumentException.class, () -> receiver.onFeed(A, foreign));
        assertEquals(before, receiver.view());
        assertThrows(IllegalArgumentException.class, () -> receiver.onFeed(A, ByteBuffer.allocate(0)));
        assertEquals(before, receiver.view());
    }

    @Test
    void endOfSessionRemainsRecoveringUntilMissingMessageArrives() {
        var receiver = liveReceiver();
        receiver.onFeed(A, packet(SESSION, 1, new BookEvent.Add(1, Side.BUY, 9990, 10)));
        receiver.onFeed(A, packet(SESSION, 3, new BookEvent.Add(3, Side.BUY, 9980, 30)));
        receiver.onFeed(A, SyntheticItch.end(SESSION, 4).buffer());
        assertEquals(RECOVERING, receiver.view().state());
        assertFalse(receiver.view().tradingReady());
        assertEquals(2, receiver.reRequest().orElseThrow().firstSequence());
        assertEquals(1, receiver.reRequest().orElseThrow().count());

        receiver.onFeed(B, packet(SESSION, 2, new BookEvent.Add(2, Side.SELL, 10010, 20)));

        assertEquals(ENDED, receiver.view().state());
        assertFalse(receiver.view().tradingReady());
        assertTrue(receiver.reRequest().isEmpty());
        assertEquals(4, receiver.view().active().orElseThrow().expectedSequence());
        assertEquals(2, receiver.view().active().orElseThrow().l3().bids().size());
    }

    @Test
    void failedNewSessionBootstrapDoesNotReplacePreviousActiveBook() {
        var receiver = liveReceiver();
        receiver.onFeed(A, packet(SESSION, 1, new BookEvent.Add(1, Side.BUY, 9990, 10)));
        receiver.onFeed(A, SyntheticItch.end(SESSION, 2).buffer());
        var previous = receiver.view().active();
        receiver.beginSession(new ItchSessionReceiver.Session(NEXT_SESSION, 7, 1), 1);
        receiver.onFeed(A, packet(NEXT_SESSION, 2, new BookEvent.Add(2, Side.SELL, 10010, 20)));

        assertThrows(IllegalArgumentException.class, () -> receiver.installSnapshot(snapshot(NEXT_SESSION, 1)));

        assertEquals(FAILED, receiver.view().state());
        assertFalse(receiver.view().tradingReady());
        assertEquals(previous, receiver.view().active());
        assertEquals(SESSION, receiver.view().activeSession().orElseThrow());
        assertEquals(NEXT_SESSION, receiver.view().receivingSession());
    }

    @Test
    void bootstrapCapacityFailureDoesNotCommitAdditionalBytesOrActiveBook() {
        var receiver = receiver(1, 36);
        receiver.onFeed(A, packet(SESSION, 1, new BookEvent.Add(1, Side.BUY, 9990, 10)));

        assertThrows(IllegalArgumentException.class, () -> receiver.onFeed(B,
                packet(SESSION, 2, new BookEvent.Add(2, Side.SELL, 10010, 20))));

        assertEquals(FAILED, receiver.view().state());
        assertEquals(36, receiver.view().bootstrapBytes());
        assertTrue(receiver.view().active().isEmpty());
        assertFalse(receiver.view().tradingReady());
    }

    private static ItchSessionReceiver receiver(int maxMessages, long maxBytes) {
        return new ItchSessionReceiver(new ItchSessionReceiver.Session(SESSION, 7, 1), 1, maxMessages, maxBytes);
    }

    @Test
    void domainFailureWhileClosingGapRollsBackEntireContiguousBatch() {
        var receiver = liveReceiver();
        receiver.onFeed(A, packet(SESSION, 2, new BookEvent.Execute(999, 1)));
        var before = receiver.view().active();
        assertEquals(RECOVERING, receiver.view().state());

        assertThrows(java.util.NoSuchElementException.class, () -> receiver.onFeed(B,
                packet(SESSION, 1, new BookEvent.Add(1, Side.BUY, 9990, 10))));

        assertEquals(FAILED, receiver.view().state());
        assertEquals(before, receiver.view().active(), "Book, sequence, buffer and disposition must all remain unchanged");
        assertEquals(EMPTY, receiver.view().active().orElseThrow().l3());
    }

    @Test
    void recoveryBufferOverflowKeepsPreviouslyBufferedMessagesAndSequence() {
        var receiver = receiver(1, 36);
        receiver.installSnapshot(snapshot(SESSION, 1));
        receiver.onFeed(A, packet(SESSION, 3, new BookEvent.Add(3, Side.BUY, 9990, 10)));
        var before = receiver.view().active();
        assertEquals(1, before.orElseThrow().bufferedMessages());

        assertThrows(IllegalArgumentException.class, () -> receiver.onFeed(B,
                packet(SESSION, 4, new BookEvent.Add(4, Side.SELL, 10010, 20))));

        assertEquals(FAILED, receiver.view().state());
        assertEquals(before, receiver.view().active());
    }

    private static ItchSessionReceiver liveReceiver() {
        var receiver = receiver(8, 4096);
        receiver.installSnapshot(snapshot(SESSION, 1));
        return receiver;
    }

    private static ItchSessionReceiver.BootstrapSnapshot snapshot(String session, long nextSequence) {
        return new ItchSessionReceiver.BootstrapSnapshot(session, 7, 1, nextSequence, EMPTY);
    }

    private static ByteBuffer packet(String session, long sequence, BookEvent event) {
        return SyntheticItch.packet(session, sequence, SyntheticItch.encode(event, 7, sequence)).buffer();
    }
}
