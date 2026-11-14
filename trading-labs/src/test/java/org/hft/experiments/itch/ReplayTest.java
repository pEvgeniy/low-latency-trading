package org.hft.experiments.itch;

import org.hft.experiments.orderbook.BookSnapshot;
import org.hft.experiments.orderbook.L2Projection;
import org.hft.experiments.orderbook.Order;
import org.hft.experiments.orderbook.Side;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.TreeMap;

import static org.hft.experiments.itch.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class ReplayTest {
    /** In-memory protocol mock, not a UDP socket: response bytes are delivered on the unicast path. */
    private static final class MockReRequestServer {
        private final Map<Long, byte[]> messages = new TreeMap<>(Long::compareUnsigned);
        private int unicastResponses;
        private final int maxResponseMessages;

        MockReRequestServer(int maxResponseMessages, ByteBuffer... packets) {
            this.maxResponseMessages = maxResponseMessages;
            var decoder = new MoldUdp64Decoder();
            for (var bytes : packets) {
                var packet = decoder.decode(bytes);
                for (int i = 0; i < packet.messages().size(); i++) {
                    var raw = packet.messages().get(i).buffer();
                    byte[] copy = new byte[raw.remaining()];
                    raw.get(copy);
                    messages.put(packet.firstSequence() + i, copy);
                }
            }
        }

        ByteBuffer unicastResponse(ByteBuffer requestBytes) {
            var request = new MoldUdp64Decoder().decodeRequest(requestBytes);
            assertEquals(SESSION, request.session());
            var response = new ArrayList<byte[]>();
            for (int i = 0; i < Math.min(request.count(), maxResponseMessages); i++) {
                byte[] message = messages.get(request.firstSequence() + i);
                if (message == null) break;
                response.add(message);
            }
            assertFalse(response.isEmpty());
            unicastResponses++;
            return packet(request.firstSequence(), response.toArray(byte[][]::new));
        }
    }

    @Test void directReplayMatchesLiteralFinalL3AndL2() {
        var receiver = receiver();
        receiver.onMulticast(p1());
        receiver.onMulticast(p2());
        receiver.onMulticast(p3());
        receiver.onMulticast(heartbeat(6));
        var expected = new BookSnapshot(
                List.of(new BookSnapshot.Level(100, 40, List.of(new Order(3, Side.BUY, 100, 40)))),
                List.of(new BookSnapshot.Level(101, 20, List.of(new Order(2, Side.SELL, 101, 20)))));
        assertEquals(expected, receiver.view().l3());
        assertEquals(new L2Projection.Snapshot(List.of(new L2Projection.Level(100, 40, 1)),
                List.of(new L2Projection.Level(101, 20, 1))), receiver.view().l2());
        assertEquals(6, receiver.view().expectedSequence());
        assertEquals(ItchFeedHandler.State.SYNCED, receiver.view().state());
        assertTrue(receiver.reRequest().isEmpty());
    }

    @Test void missingPacketIsReRequestedAndBufferedP3AppliesOnlyAfterP2() {
        var direct = receiver();
        direct.onMulticast(p1()); direct.onMulticast(p2()); direct.onMulticast(p3());
        var receiver = receiver();
        receiver.onMulticast(p1());
        var before = receiver.view();
        receiver.onMulticast(p3());
        assertEquals(before.l3(), receiver.view().l3());
        assertEquals(before.l2(), receiver.view().l2());
        assertEquals(ItchFeedHandler.State.RECOVERING, receiver.view().state());
        assertEquals(Optional.of(new ItchFeedHandler.Gap(3, 4)), receiver.view().gap());
        assertEquals(1, receiver.view().bufferedMessages());
        assertEquals(19, receiver.view().bufferedBytes());
        assertEquals(new MoldUdp64Decoder.Request(SESSION, 3, 2), receiver.reRequest().orElseThrow());
        var server = new MockReRequestServer(2, p1(), p2(), p3());
        receiver.onUnicast(server.unicastResponse(receiver.reRequest().orElseThrow().encode()));
        assertEquals(1, server.unicastResponses);
        assertEquals(direct.view().l3(), receiver.view().l3());
        assertEquals(direct.view().l2(), receiver.view().l2());
        assertEquals(6, receiver.view().expectedSequence());
        assertEquals(0, receiver.view().bufferedMessages());
        assertEquals(ItchFeedHandler.State.SYNCED, receiver.view().state());
    }

    @Test void heartbeatDetectsMissingFinalMessageWithoutAnotherMarketDataPacket() {
        var receiver = receiver();
        receiver.onMulticast(p1()); receiver.onMulticast(p2());
        var before = receiver.view();
        receiver.onMulticast(heartbeat(6));
        assertEquals(before.l3(), receiver.view().l3());
        assertEquals(Optional.of(new ItchFeedHandler.Gap(5, 5)), receiver.view().gap());
        assertEquals(0, receiver.view().bufferedMessages());
        assertEquals(ItchFeedHandler.State.RECOVERING, receiver.view().state());
        var server = new MockReRequestServer(1, p3());
        receiver.onUnicast(server.unicastResponse(receiver.reRequest().orElseThrow().encode()));
        assertEquals(6, receiver.view().expectedSequence());
        assertEquals(ItchFeedHandler.State.SYNCED, receiver.view().state());
        assertEquals(40, receiver.view().l2().bids().getFirst().totalQuantity());
    }

    @Test void administrativeAndFilteredMessagesConsumeSequenceIncludingDuringRecovery() {
        var first = packet(1, systemEvent(), add(1, 'B', 100, 60));
        var missing = packet(3, directory(), add('F', 8, 900, 'S', 200, 5),
                execute('E', 8, 900, 2, '\0', 0));
        var later = packet(6, add(2, 'S', 101, 30));
        var receiver = receiver();
        receiver.onMulticast(first);
        assertEquals(3, receiver.view().expectedSequence());
        receiver.onMulticast(later);
        assertEquals(new MoldUdp64Decoder.Request(SESSION, 3, 3), receiver.reRequest().orElseThrow());
        receiver.onUnicast(new MockReRequestServer(3, missing)
                .unicastResponse(receiver.reRequest().orElseThrow().encode()));
        assertEquals(7, receiver.view().expectedSequence());
        assertEquals(1, receiver.view().l3().asks().size());
        assertEquals(30, receiver.view().l2().asks().getFirst().totalQuantity());
        var direct = receiver();
        direct.onMulticast(first); direct.onMulticast(missing); direct.onMulticast(later);
        assertEquals(direct.view().l3(), receiver.view().l3());
        assertEquals(direct.view().l2(), receiver.view().l2());
    }

    @Test void partialReRequestResponsesAndSeveralOutOfOrderPacketsDrainInSequence() {
        var receiver = receiver();
        receiver.onMulticast(p1()); receiver.onMulticast(p3());
        receiver.onMulticast(packet(7, delete(3)));
        var server = new MockReRequestServer(1, p2(), packet(6, cancel(3, 5)));
        receiver.onUnicast(server.unicastResponse(receiver.reRequest().orElseThrow().encode()));
        assertEquals(4, receiver.view().expectedSequence());
        assertEquals(2, receiver.view().bufferedMessages());
        assertEquals(new MoldUdp64Decoder.Request(SESSION, 4, 1), receiver.reRequest().orElseThrow());
        receiver.onUnicast(server.unicastResponse(receiver.reRequest().orElseThrow().encode()));
        assertEquals(6, receiver.view().expectedSequence());
        assertEquals(new MoldUdp64Decoder.Request(SESSION, 6, 1), receiver.reRequest().orElseThrow());
        receiver.onUnicast(server.unicastResponse(receiver.reRequest().orElseThrow().encode()));
        assertEquals(8, receiver.view().expectedSequence());
        assertTrue(receiver.view().l3().bids().isEmpty());
        assertEquals(3, server.unicastResponses);
        assertEquals(ItchFeedHandler.State.SYNCED, receiver.view().state());
    }

    @Test void duplicatesStaleHeartbeatsAndOverlappingRepacketizationNeverDoubleApply() {
        var receiver = receiver();
        receiver.onMulticast(p1());
        receiver.onMulticast(packet(2, add(2, 'S', 101, 30), add(3, 'B', 100, 40)));
        assertEquals(SessionSequenceTracker.Disposition.OVERLAP, receiver.view().lastDisposition());
        assertEquals(4, receiver.view().expectedSequence());
        receiver.onUnicast(p2());
        assertEquals(5, receiver.view().expectedSequence());
        var l3 = receiver.view().l3();
        receiver.onMulticast(p2());
        assertEquals(SessionSequenceTracker.Disposition.DUPLICATE, receiver.view().lastDisposition());
        assertEquals(l3, receiver.view().l3());
        receiver.onMulticast(p1());
        receiver.onMulticast(heartbeat(2));
        assertEquals(5, receiver.view().expectedSequence());
        assertEquals(l3, receiver.view().l3());
        assertTrue(receiver.reRequest().isEmpty());
    }

    @Test void allPacketFramingAndItchMessagesAreValidatedBeforeAnyMutation() {
        var receiver = receiver();
        receiver.onMulticast(p1());
        var before = receiver.view();
        var trailing = packet(3, add(3, 'B', 100, 40), delete(1));
        trailing.limit(trailing.limit() - 1);
        byte[] badSide = add(4, 'B', 99, 1); badSide[19] = '?';
        byte[] shortItch = new byte[]{'D'};
        for (var invalid : List.of(trailing, packet(3, add(3, 'B', 100, 40), badSide),
                packet(3, add(3, 'B', 100, 40), shortItch),
                packet("OTHER00001", 3, add(3, 'B', 100, 40)))) {
            assertThrows(IllegalArgumentException.class, () -> receiver.onMulticast(invalid));
            assertEquals(before, receiver.view());
        }
    }

    @Test void invalidDomainEventRollsBackEntireContiguousPacketAndTransportState() {
        var receiver = receiver();
        receiver.onMulticast(p1());
        var before = receiver.view();
        assertThrows(IllegalArgumentException.class,
                () -> receiver.onMulticast(packet(3, add(3, 'B', 100, 40), execute(2, 31))));
        assertEquals(before, receiver.view());
        receiver.onMulticast(p2());
        assertEquals(5, receiver.view().expectedSequence());
    }

    @Test void invalidBufferedEventCannotPublishPartialRecovery() {
        var receiver = receiver();
        receiver.onMulticast(p1());
        receiver.onMulticast(packet(5, delete(999)));
        var before = receiver.view();
        assertThrows(java.util.NoSuchElementException.class, () -> receiver.onUnicast(p2()));
        assertEquals(before, receiver.view());
        assertEquals(3, receiver.view().expectedSequence());
    }

    @Test void boundedBufferRejectsCountAndByteOverflowWithoutChangingAnyState() {
        for (var receiver : List.of(receiver(0, 4096), receiver(16, 18))) {
            receiver.onMulticast(p1());
            var before = receiver.view();
            assertThrows(IllegalArgumentException.class, () -> receiver.onMulticast(p3()));
            assertEquals(before, receiver.view());
            receiver.onMulticast(p2()); // Capacity limits only retained future messages.
            receiver.onMulticast(p3());
            assertEquals(6, receiver.view().expectedSequence());
        }
        var receiver = receiver(1, 19);
        receiver.onMulticast(p1()); receiver.onMulticast(p3());
        var before = receiver.view();
        receiver.onMulticast(p3()); // Duplicate future message consumes no additional capacity.
        assertEquals(before, receiver.view());
        assertThrows(IllegalArgumentException.class, () -> receiver.onMulticast(packet(6, delete(3))));
        assertEquals(before, receiver.view());
    }

    @Test void conflictingBufferedPayloadIsRejectedButDetachedSourceCannotCorruptIt() {
        var receiver = receiver();
        receiver.onMulticast(p1());
        var later = p3();
        receiver.onMulticast(later);
        var before = receiver.view();
        later.putLong(33, 999); // Overwrite the source D reference after buffering.
        assertThrows(IllegalArgumentException.class, () -> receiver.onMulticast(later));
        assertEquals(before, receiver.view());
        receiver.onUnicast(p2());
        assertEquals(6, receiver.view().expectedSequence());
        assertEquals(List.of(3L), receiver.view().l3().bids().getFirst().orders().stream().map(Order::orderId).toList());
    }

    @Test void endOfSessionDetectsTailGapAndAllowsRecoveryBeforeEnding() {
        var receiver = receiver();
        receiver.onMulticast(p1()); receiver.onMulticast(p2());
        receiver.onMulticast(end(6));
        assertEquals(Optional.of(new ItchFeedHandler.Gap(5, 5)), receiver.view().gap());
        assertEquals(ItchFeedHandler.State.RECOVERING, receiver.view().state());
        receiver.onUnicast(p3());
        assertEquals(ItchFeedHandler.State.ENDED, receiver.view().state());
        receiver.onMulticast(end(6));
        var before = receiver.view();
        assertThrows(IllegalArgumentException.class, () -> receiver.onMulticast(packet(6, delete(3))));
        assertEquals(before, receiver.view());
        assertThrows(IllegalArgumentException.class, () -> receiver.onMulticast(end(5)));
        assertEquals(before, receiver.view());
    }

    @Test void largeHeartbeatGapProducesBoundedRequestWithoutAllocatingGapSizedStorage() {
        var receiver = receiver();
        receiver.onMulticast(heartbeat(-1L)); // uint64 max, not signed -1.
        assertEquals(new MoldUdp64Decoder.Request(SESSION, 1, 65534), receiver.reRequest().orElseThrow());
        assertEquals(0, receiver.view().bufferedMessages());
        assertEquals(1, receiver.view().expectedSequence());
    }

    @Test void allSevenBookTypesReplayExactlyWithFilteredMessagesAndOutOfOrderRecovery() {
        var packets = List.of(
                packet(1, systemEvent(), directory(), add(1, 'B', 100, 60),
                        add('F', TARGET, 2, 'B', 100, 40), add(3, 'S', 101, 30), add(4, 'S', 101, 70)),
                packet(7, execute(3, 30), execute('C', TARGET, 4, 20, 'N', 102),
                        cancel(1, 10), replace(1, 5, 100, 25)),
                packet(11, execute(5, 5), delete(2), add('F', 8, 900, 'S', 200, 7), cancel(4, 50)),
                packet(15, add(6, 'S', 102, 40), replace(5, 7, 99, 15), execute(7, 5), add(8, 'B', 99, 30)));
        var direct = receiver();
        packets.forEach(direct::onMulticast);
        var recovered = receiver();
        recovered.onMulticast(packets.get(0));
        var beforeGap = recovered.view();
        recovered.onMulticast(packets.get(3));
        recovered.onMulticast(packets.get(2));
        recovered.onMulticast(heartbeat(19));
        assertEquals(beforeGap.l3(), recovered.view().l3());
        assertEquals(new MoldUdp64Decoder.Request(SESSION, 7, 4), recovered.reRequest().orElseThrow());
        var server = new MockReRequestServer(2, packets.get(1));
        recovered.onUnicast(server.unicastResponse(recovered.reRequest().orElseThrow().encode()));
        assertEquals(9, recovered.view().expectedSequence());
        recovered.onUnicast(server.unicastResponse(recovered.reRequest().orElseThrow().encode()));
        assertEquals(19, recovered.view().expectedSequence());
        assertEquals(direct.view().l3(), recovered.view().l3());
        assertEquals(direct.view().l2(), recovered.view().l2());
        assertEquals(new BookSnapshot(List.of(new BookSnapshot.Level(99, 40,
                        List.of(new Order(7, Side.BUY, 99, 10), new Order(8, Side.BUY, 99, 30)))),
                List.of(new BookSnapshot.Level(102, 40, List.of(new Order(6, Side.SELL, 102, 40))))),
                recovered.view().l3());
        assertEquals(new L2Projection.Snapshot(List.of(new L2Projection.Level(99, 40, 2)),
                List.of(new L2Projection.Level(102, 40, 1))), recovered.view().l2());
        assertEquals(OptionalLong.of(10), new L2Projection(recovered.view().l3()).quantityAhead(8));
        assertEquals(OptionalLong.of(3), recovered.view().l2().spreadTicks());
    }

    @Test void unsignedSequencesCrossSignedBoundaryButNeverWrapPastUint64Max() {
        var receiver = new ItchFeedHandler(SESSION, Long.MAX_VALUE, TARGET, 1, 2, 100);
        receiver.onMulticast(packet(Long.MAX_VALUE, systemEvent(), add(1, 'B', 100, 10)));
        assertEquals(Long.MIN_VALUE + 1, receiver.view().expectedSequence());
        assertEquals(10, receiver.view().l2().bids().getFirst().totalQuantity());
        var exhausted = new ItchFeedHandler(SESSION, -2L, TARGET, 1, 2, 100);
        exhausted.onMulticast(packet(-2L, systemEvent()));
        assertEquals(-1L, exhausted.view().expectedSequence());
        var before = exhausted.view();
        assertThrows(IllegalArgumentException.class, () -> exhausted.onMulticast(packet(-1L, systemEvent())));
        assertEquals(before, exhausted.view());
        exhausted.onMulticast(end(-1L));
        assertEquals(ItchFeedHandler.State.ENDED, exhausted.view().state());
    }
}
