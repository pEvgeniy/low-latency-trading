package org.hft.experiments.itch;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ReadOnlyBufferException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

import static org.hft.experiments.itch.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class DecoderTest {
    private final MoldUdp64Decoder mold = new MoldUdp64Decoder();
    private final Itch50Decoder itch = new Itch50Decoder();

    private static ByteBuffer hex(String value) {
        return ByteBuffer.wrap(HexFormat.of().parseHex(value.replace(" ", "")));
    }

    @Test void literalGoldenItchMessagesDecodeOfficialOffsetsAndUnsignedFields() {
        String header = "1234 abcd 010203040506";
        String reference = "0102030405060708";
        String addFields = reference + "42 ffffffff 4141504c20202020 000186a0";
        var a = assertInstanceOf(Itch50Decoder.Add.class, itch.decode(hex("41" + header + addFields)));
        assertEquals(new Itch50Decoder.Header('A', 0x1234, 0xabcd, 0x010203040506L), a.header());
        assertEquals(0x0102030405060708L, a.orderReference());
        assertEquals('B', a.side());
        assertEquals(0xffff_ffffL, a.shares());
        assertEquals("AAPL    ", a.stock());
        assertEquals(100000, a.price());
        assertEquals("", a.attribution());
        var f = assertInstanceOf(Itch50Decoder.Add.class,
                itch.decode(hex("46" + header + addFields + "41424344")));
        assertEquals('F', f.header().type());
        assertEquals("ABCD", f.attribution());
        assertEquals(a.orderReference(), f.orderReference());
        assertEquals(a.shares(), f.shares());

        String execution = reference + "80000001 ffeeddccbbaa9988";
        var e = assertInstanceOf(Itch50Decoder.Execute.class, itch.decode(hex("45" + header + execution)));
        assertEquals(0x8000_0001L, e.shares());
        assertEquals(0xffeeddccbbaa9988L, e.matchNumber());
        assertEquals(a.orderReference(), e.orderReference());
        var c = assertInstanceOf(Itch50Decoder.Execute.class,
                itch.decode(hex("43" + header + execution + "4e 00030d40")));
        assertEquals('N', c.printable());
        assertEquals(200000, c.executionPrice());
        assertEquals(e.matchNumber(), c.matchNumber());

        var x = assertInstanceOf(Itch50Decoder.Cancel.class,
                itch.decode(hex("58" + header + reference + "ffffffff")));
        assertEquals(0xffff_ffffL, x.shares());
        assertEquals(a.orderReference(), x.orderReference());
        var d = assertInstanceOf(Itch50Decoder.Delete.class, itch.decode(hex("44" + header + reference)));
        assertEquals(a.orderReference(), d.orderReference());
        var u = assertInstanceOf(Itch50Decoder.Replace.class,
                itch.decode(hex("55" + header + reference + "8000000000000001 ffffffff 000186a0")));
        assertEquals(a.orderReference(), u.oldReference());
        assertEquals(0x8000000000000001L, u.newReference());
        assertEquals(0xffff_ffffL, u.shares());
        assertEquals(100000, u.price());
    }

    @Test void literalMoldPacketHasTwoLengthPrefixedMessagesAndMessageSequences() {
        var bytes = hex("54455354303030303031 0000000000000001 0002"
                + "000c 53000000000000000000004f"
                + "0013 440007007b0001020304050000000000000001");
        var packet = mold.decode(bytes);
        assertEquals(SESSION, packet.session());
        assertEquals(1, packet.firstSequence());
        assertEquals(2, packet.count());
        assertEquals(12, packet.messages().getFirst().length());
        assertInstanceOf(Itch50Decoder.Ignored.class, itch.decode(packet.messages().getFirst().buffer()));
        assertEquals(1, assertInstanceOf(Itch50Decoder.Delete.class,
                itch.decode(packet.messages().get(1).buffer())).orderReference());
    }

    @Test void truncationCountMismatchTrailingBytesAndBadRegionsAreRejected() {
        byte[] valid = p1().array();
        for (int size = 0; size < valid.length; size++) {
            byte[] truncated = Arrays.copyOf(valid, size);
            assertThrows(IllegalArgumentException.class, () -> mold.decode(ByteBuffer.wrap(truncated)), "length " + size);
        }
        for (int count : new int[]{0, 1, 3, 65535}) {
            byte[] corrupt = valid.clone();
            ByteBuffer.wrap(corrupt).putShort(18, (short) count);
            assertThrows(IllegalArgumentException.class, () -> mold.decode(ByteBuffer.wrap(corrupt)));
        }
        assertThrows(IllegalArgumentException.class, () -> mold.decode(ByteBuffer.wrap(Arrays.copyOf(valid, valid.length + 1))));
        for (int[] range : new int[][]{{-1, 1}, {0, -1}, {1, valid.length}, {Integer.MAX_VALUE, 1}, {0, Integer.MAX_VALUE}}) {
            assertThrows(IllegalArgumentException.class, () -> mold.decode(ByteBuffer.wrap(valid), range[0], range[1]));
        }
        var limited = ByteBuffer.wrap(valid).limit(valid.length - 1);
        assertThrows(IllegalArgumentException.class, () -> mold.decode(limited, 0, valid.length));
        byte[] badLength = valid.clone();
        ByteBuffer.wrap(badLength).putShort(20, (short) 0xffff);
        assertThrows(IllegalArgumentException.class, () -> mold.decode(ByteBuffer.wrap(badLength)));
    }

    @Test void zeroLengthAndUnsignedLengthAreMoldFramingFactsNotItchMessages() {
        var empty = mold.decode(packet(1, new byte[0]));
        assertEquals(0, empty.messages().getFirst().length());
        assertThrows(IllegalArgumentException.class, () -> itch.decode(empty.messages().getFirst().buffer()));
        assertEquals(32768, mold.decode(packet(1, new byte[32768])).messages().getFirst().length());
    }

    @Test void directReadonlyOffsetInputsArePreservedAndDecodedBlocksAreDetached() {
        byte[] valid = p1().array();
        var input = ByteBuffer.allocateDirect(valid.length + 9).order(ByteOrder.LITTLE_ENDIAN);
        input.position(5).put(valid).limit(5 + valid.length).position(5);
        var packet = mold.decode(input.asReadOnlyBuffer());
        assertEquals(5, input.position());
        assertEquals(5 + valid.length, input.limit());
        assertEquals(ByteOrder.LITTLE_ENDIAN, input.order());
        assertEquals(packet, mold.decode(input, 5, valid.length));
        var message = packet.messages().getFirst();
        var expected = itch.decode(message.buffer());
        input.put(27, (byte) 0);
        assertEquals(expected, itch.decode(message.buffer()));
        assertThrows(ReadOnlyBufferException.class, () -> message.buffer().put(0, (byte) 0));
        message.buffer().position(2);
        assertEquals(0, message.buffer().position());
        assertThrows(UnsupportedOperationException.class, () -> packet.messages().clear());
        var framed = ByteBuffer.allocate(50).order(ByteOrder.LITTLE_ENDIAN);
        framed.position(4).put(add(1, 'S', 100, 4)).limit(40).position(4);
        var decoded = itch.decode(framed);
        assertEquals('S', assertInstanceOf(Itch50Decoder.Add.class, decoded).side());
        assertEquals(4, framed.position());
        assertEquals(decoded, itch.decode(framed, 4, 36));
    }

    @Test void everySupportedBookTypeRejectsEveryTruncationAndExtraByte() {
        var messages = List.of(add(1, 'B', 100, 10), add('F', TARGET, 2, 'S', 101, 20),
                execute(1, 1), execute('C', TARGET, 2, 1, 'Y', 102), cancel(1, 1), delete(1), replace(1, 3, 101, 5));
        for (byte[] message : messages) {
            for (int size = 0; size < message.length; size++) {
                byte[] shortMessage = Arrays.copyOf(message, size);
                assertThrows(IllegalArgumentException.class, () -> itch.decode(ByteBuffer.wrap(shortMessage)));
            }
            assertThrows(IllegalArgumentException.class,
                    () -> itch.decode(ByteBuffer.wrap(Arrays.copyOf(message, message.length + 1))));
        }
    }

    @Test void unknownTypesBadAlphaSidePrintableAndSessionAreExplicitErrors() {
        byte[] side = add(1, 'B', 100, 10);
        side[19] = 'Z';
        byte[] alpha = add(1, 'B', 100, 10);
        alpha[24] = (byte) 0xff;
        byte[] printable = execute('C', TARGET, 1, 1, 'Z', 101);
        byte[] unknown = systemEvent();
        unknown[0] = '?';
        for (byte[] bad : List.of(side, alpha, printable, unknown)) {
            assertThrows(IllegalArgumentException.class, () -> itch.decode(ByteBuffer.wrap(bad)));
        }
        byte[] badSession = p1().array();
        badSession[0] = (byte) 0xff;
        assertThrows(IllegalArgumentException.class, () -> mold.decode(ByteBuffer.wrap(badSession)));
    }

    @Test void controlPacketsAndRequestsUseExactTwentyByteWireFormat() {
        assertTrue(mold.decode(heartbeat(6)).heartbeat());
        assertTrue(mold.decode(end(6)).endOfSession());
        assertTrue(mold.decode(end(6)).messages().isEmpty());
        var request = new MoldUdp64Decoder.Request(SESSION, 3, 2);
        assertEquals(request, mold.decodeRequest(request.encode()));
        assertEquals(hex("54455354303030303031 0000000000000003 0002"), request.encode());
        var maximumRequest = new MoldUdp64Decoder.Request(SESSION, 3, 65535);
        assertEquals(maximumRequest, mold.decodeRequest(maximumRequest.encode()));
        for (int count : new int[]{-1, 0, 65536}) {
            assertThrows(IllegalArgumentException.class, () -> new MoldUdp64Decoder.Request(SESSION, 3, count));
        }
        assertThrows(IllegalArgumentException.class, () -> mold.decodeRequest(p1()));
        assertThrows(IllegalArgumentException.class, () -> mold.decodeRequest(heartbeat(6)));
    }
}
