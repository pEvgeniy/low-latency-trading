package org.hft.experiments.pipeline;

import org.agrona.concurrent.UnsafeBuffer;
import org.hft.experiments.orderbook.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
class BookPipelineTest {
    private final L3Codec codec = new L3Codec();

    private byte[] frame(long sequence, BookEvent change) {
        byte[] bytes = new byte[L3Codec.FRAME_BYTES];
        codec.encode(new UnsafeBuffer(bytes), 0, new L3Codec.Event(sequence, change));
        return bytes;
    }

    private void apply(BookReconstructor book, long sequence, BookEvent change) {
        byte[] bytes = frame(sequence, change);
        book.onFrame(new UnsafeBuffer(bytes), 0, bytes.length);
    }

    @Test void allEventsRoundTripAtOffsetWithLongQuantitiesAndDetachedPayload() {
        var buffer = new UnsafeBuffer(new byte[80]);
        var changes = List.of(new BookEvent.Add(1, Side.SELL, Long.MAX_VALUE, Long.MAX_VALUE),
                new BookEvent.Execute(1, 2), new BookEvent.CancelPartial(1, 3),
                new BookEvent.Delete(1), new BookEvent.Replace(1, 2, 101, 8));
        for (var change : changes) {
            var event = new L3Codec.Event(7, change);
            codec.encode(buffer, 5, event);
            var decoded = codec.decode(buffer, 5, L3Codec.FRAME_BYTES);
            buffer.setMemory(0, 80, (byte) 0);
            assertEquals(event, decoded);
        }
    }

    @Test void rejectsEveryTruncationHeaderMismatchBoundsAndInvalidFieldBeforeMutation() {
        byte[] valid = frame(2, new BookEvent.Add(2, Side.SELL, 101, 7));
        var invalid = new ArrayList<byte[]>();
        for (int offset : new int[]{0, 2, 4, 6}) {
            byte[] bytes = valid.clone();
            new UnsafeBuffer(bytes).putShort(offset, (short) 99, ByteOrder.BIG_ENDIAN);
            invalid.add(bytes);
        }
        // sequence, orderId, newId, price, quantity, type, side (8-byte SBE header).
        for (int offset : new int[]{8, 16, 24, 32, 40, 48, 49}) {
            byte[] bytes = valid.clone();
            var buffer = new UnsafeBuffer(bytes);
            if (offset == 24) buffer.putLong(offset, 9, ByteOrder.BIG_ENDIAN);
            else if (offset >= 48) buffer.putByte(offset, (byte) 9);
            else buffer.putLong(offset, 0, ByteOrder.BIG_ENDIAN);
            invalid.add(bytes);
        }
        for (int length = 0; length <= L3Codec.FRAME_BYTES + 1; length++) {
            if (length == L3Codec.FRAME_BYTES) continue;
            invalid.add(java.util.Arrays.copyOf(valid, length));
        }
        for (byte[] bytes : invalid) {
            var book = new BookReconstructor(1);
            apply(book, 1, new BookEvent.Add(1, Side.BUY, 100, 10));
            var before = book.result();
            book.onFrame(new UnsafeBuffer(bytes), 0, bytes.length);
            assertFrozen(before, book.result());
            apply(book, 2, new BookEvent.Delete(1));
            assertFrozen(before, book.result());
        }
        var buffer = new UnsafeBuffer(valid);
        for (int offset : new int[]{-1, 1, Integer.MAX_VALUE})
            assertThrows(IllegalArgumentException.class, () -> codec.decode(buffer, offset, valid.length));
        assertThrows(IllegalArgumentException.class, () -> codec.decode(buffer, 0, -1));
    }

    @Test void eventSpecificFieldsAreCanonicalAndInvalidEncodeLeavesBufferUnchanged() {
        var invalidChanges = List.of(new BookEvent.Add(0, Side.BUY, 100, 1),
                new BookEvent.Add(1, Side.BUY, 0, 1), new BookEvent.Execute(1, 0),
                new BookEvent.CancelPartial(1, -1), new BookEvent.Delete(0),
                new BookEvent.Replace(1, 1, 100, 1), new BookEvent.Replace(1, 0, 100, 1));
        byte[] bytes = frame(1, new BookEvent.Delete(1));
        byte[] before = bytes.clone();
        for (var change : invalidChanges) {
            assertThrows(IllegalArgumentException.class,
                    () -> codec.encode(new UnsafeBuffer(bytes), 0, new L3Codec.Event(1, change)));
            assertArrayEquals(before, bytes);
        }
        for (var change : List.of(new BookEvent.Delete(1), new BookEvent.Execute(1, 1),
                new BookEvent.CancelPartial(1, 1), new BookEvent.Replace(1, 2, 100, 1))) {
            byte[] corrupt = frame(1, change);
            new UnsafeBuffer(corrupt).putByte(49, (byte) 1); // only ADD carries side
            assertThrows(IllegalArgumentException.class, () -> codec.decode(new UnsafeBuffer(corrupt), 0, corrupt.length));
        }
    }

    @Test void sequenceGapDuplicateOutOfOrderAndExhaustionFreezeBook() {
        for (long sequence : new long[]{1, 3, 100}) {
            var book = new BookReconstructor(1);
            apply(book, 1, new BookEvent.Add(1, Side.BUY, 100, 10));
            var before = book.result();
            apply(book, sequence, new BookEvent.Delete(1));
            assertFrozen(before, book.result());
            apply(book, 2, new BookEvent.Delete(1));
            assertFrozen(before, book.result());
        }
        var exhausted = new BookReconstructor(Long.MAX_VALUE);
        var before = exhausted.result();
        apply(exhausted, Long.MAX_VALUE, new BookEvent.Add(1, Side.BUY, 100, 10));
        assertFrozen(before, exhausted.result());
    }

    @Test void contextualInvalidEventsAndOverflowPreserveWholeStateIncludingFifo() {
        for (var invalid : List.of(new BookEvent.Add(1, Side.SELL, 100, 1),
                new BookEvent.Execute(99, 1), new BookEvent.Execute(1, 11),
                new BookEvent.CancelPartial(1, 10), new BookEvent.Delete(99),
                new BookEvent.Replace(1, 2, 200, 1), new BookEvent.Replace(99, 3, 200, 1),
                new BookEvent.Replace(1, 3, 100, Long.MAX_VALUE),
                new BookEvent.Add(3, Side.BUY, 100, Long.MAX_VALUE))) {
            var book = new BookReconstructor(1);
            apply(book, 1, new BookEvent.Add(1, Side.BUY, 100, 10));
            apply(book, 2, new BookEvent.Add(2, Side.BUY, 100, 20));
            var before = book.result();
            apply(book, 3, invalid);
            assertFrozen(before, book.result());
        }
    }

    @Test void replacementPreservesSideAndMovesToTailThenFullExecuteAndDeleteRemoveLevels() {
        var book = new BookReconstructor(1);
        apply(book, 1, new BookEvent.Add(1, Side.BUY, 100, 10));
        apply(book, 2, new BookEvent.Add(2, Side.BUY, 100, 20));
        apply(book, 3, new BookEvent.Execute(1, 2));
        apply(book, 4, new BookEvent.CancelPartial(2, 3));
        assertEquals(List.of(new Order(1, Side.BUY, 100, 8), new Order(2, Side.BUY, 100, 17)),
                book.result().snapshot().bids().getFirst().orders());
        apply(book, 5, new BookEvent.Replace(1, 3, 100, 9));
        assertEquals(List.of(new Order(2, Side.BUY, 100, 17), new Order(3, Side.BUY, 100, 9)),
                book.result().snapshot().bids().getFirst().orders());
        apply(book, 6, new BookEvent.Replace(3, 1, 101, 4));
        assertEquals(new Order(1, Side.BUY, 101, 4), book.result().snapshot().bids().getFirst().orders().getFirst());
        apply(book, 7, new BookEvent.Execute(1, 4));
        apply(book, 8, new BookEvent.Delete(2));
        assertEquals(new BookSnapshot(List.of(), List.of()), book.result().snapshot());
        assertEquals(BookReconstructor.State.SYNCED, book.result().state());
    }

    @Test void readySlotIsNotReusedUntilBookReturnsOwnership() {
        var handoff = new EventHandoff(1);
        var first = new EventHandoff.Delivery(new L3Codec.Event(1, new BookEvent.Add(1, Side.BUY, 100, 10)), null);
        var second = new EventHandoff.Delivery(new L3Codec.Event(2, new BookEvent.Delete(1)), null);
        var book = new BookReconstructor(1);
        assertTrue(handoff.offer(first));
        assertFalse(handoff.offer(second));
        assertTrue(handoff.poll(book));
        assertTrue(handoff.offer(second));
        assertTrue(handoff.poll(book));
        assertFalse(handoff.poll(book));
        assertEquals(3, book.result().expectedSequence());
        assertTrue(book.result().snapshot().bids().isEmpty());
    }

    @Test void fourTransportAndThreadVariantsMatchDirectReplayExactly() throws Exception {
        var events = DeterministicFeed.events(300);
        var reference = new OrderBook();
        events.forEach(event -> reference.apply(event.change()));
        for (var transport : AeronBookPipeline.Transport.values()) {
            for (var mode : AeronBookPipeline.Mode.values()) {
                var result = AeronBookPipeline.run(events, transport, mode, 1, Duration.ofSeconds(10));
                assertEquals(BookReconstructor.State.SYNCED, result.state(), result.rejection());
                assertEquals(events.size() + 1L, result.expectedSequence());
                assertEquals(reference.snapshot(Integer.MAX_VALUE), result.snapshot());
                assertEquals(reference.checksum(), result.checksum());
            }
        }
    }

    @Test void bothWorkersDrainAfterGapDuplicateMalformedAndContextualInvalidInput() throws Exception {
        for (var mode : AeronBookPipeline.Mode.values()) {
            for (int fault = 0; fault < 4; fault++) {
                var frames = new ArrayList<byte[]>();
                frames.add(frame(1, new BookEvent.Add(1, Side.BUY, 100, 10)));
                frames.add(switch (fault) {
                    case 0 -> frame(3, new BookEvent.Delete(1));
                    case 1 -> frame(1, new BookEvent.Delete(1));
                    case 2 -> new byte[]{1, 2, 3};
                    default -> frame(2, new BookEvent.Execute(1, 11));
                });
                frames.add(frame(2, new BookEvent.Delete(1)));
                var result = AeronBookPipeline.runFrames(frames, AeronBookPipeline.Transport.IPC,
                        mode, 1, Duration.ofSeconds(10));
                assertEquals(BookReconstructor.State.DESYNCED, result.state());
                assertEquals(2, result.expectedSequence());
                assertEquals(List.of(new Order(1, Side.BUY, 100, 10)), result.snapshot().bids().getFirst().orders());
            }
        }
    }

    @Test void deadlineFailureStopsAllWorkersAndResources() {
        assertThrows(IllegalStateException.class, () -> AeronBookPipeline.run(DeterministicFeed.events(1),
                AeronBookPipeline.Transport.IPC, AeronBookPipeline.Mode.SPSC, 1, Duration.ofNanos(1)));
        assertTrue(Thread.getAllStackTraces().keySet().stream()
                .noneMatch(thread -> thread.isAlive() && (thread.getName().equals("L3Receiver") || thread.getName().equals("L3Book"))));
    }

    @Test void interruptionDuringReplayStopsReceiverAndBookBeforeReturning() throws Exception {
        byte[] frame = frame(1, new BookEvent.Add(1, Side.BUY, 100, 10));
        var failure = new AtomicReference<Throwable>();
        Thread caller = new Thread(() -> {
            try {
                AeronBookPipeline.runFrames(Collections.nCopies(1_000_000, frame), AeronBookPipeline.Transport.IPC,
                        AeronBookPipeline.Mode.SPSC, 1, Duration.ofSeconds(15));
            } catch (Throwable error) { failure.set(error); }
        }, "L3ReplayCaller");
        caller.start();
        try {
            long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
            while (Thread.getAllStackTraces().keySet().stream().noneMatch(t -> t.getName().equals("L3Book") && t.isAlive())) {
                assertTrue(caller.isAlive(), "Replay returned before interruption");
                assertTrue(System.nanoTime() - deadline < 0, "Book worker never started");
                Thread.yield();
            }
            caller.interrupt();
            caller.join(5_000);
            assertFalse(caller.isAlive(), "Caller did not stop");
            assertNotNull(failure.get());
            assertTrue(Thread.getAllStackTraces().keySet().stream()
                    .noneMatch(t -> t.isAlive() && (t.getName().equals("L3Receiver") || t.getName().equals("L3Book"))));
        } finally {
            caller.interrupt();
            caller.join(5_000);
        }
    }

    private static void assertFrozen(BookReconstructor.Result before, BookReconstructor.Result after) {
        assertEquals(BookReconstructor.State.DESYNCED, after.state());
        assertNotNull(after.rejection());
        assertEquals(before.expectedSequence(), after.expectedSequence());
        assertEquals(before.snapshot(), after.snapshot());
        assertEquals(before.checksum(), after.checksum());
    }
}
