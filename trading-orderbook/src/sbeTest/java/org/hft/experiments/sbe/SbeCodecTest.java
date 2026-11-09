package org.hft.experiments.sbe;

import org.agrona.concurrent.UnsafeBuffer;
import org.hft.sbe.generated.v0.MarketEventDecoder;
import org.hft.sbe.generated.v0.MessageHeaderDecoder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.*;

class SbeCodecTest {
    private final SbeMarketCodec codec = new SbeMarketCodec();
    private final SbeMarketCodec.Consumer unexpected = (s,t,id,p,q,e,side,r) -> fail("Invalid frame reached consumer");

    private void valid(UnsafeBuffer buffer, int offset) {
        codec.encode(buffer, offset, 123, -456, 789, 101112, 13, (byte) 1, (byte) 2, (short) 0);
    }

    @Test void roundTripAllEightFieldsAndExact48BytesAtNonzeroOffset() {
        var buffer = new UnsafeBuffer(new byte[64]);
        valid(buffer, 5);
        byte[] expected = ByteBuffer.allocate(48).order(ByteOrder.BIG_ENDIAN)
                .putShort((short) 40).putShort((short) 1).putShort((short) 17).putShort((short) 0)
                .putLong(123).putLong(-456).putLong(789).putLong(101112).putInt(13)
                .put((byte) 1).put((byte) 2).putShort((short) 0).array();
        byte[] actual = new byte[48];
        buffer.getBytes(5, actual);
        assertArrayEquals(expected, actual); // independent manual bytes, not another generated encoder
        assertEquals(48, SbeMarketCodec.MESSAGE_BYTES);
        long[] fields = new long[8];
        codec.decode(buffer, 5, 48, (s,t,id,p,q,e,side,r) -> {
            fields[0]=s; fields[1]=t; fields[2]=id; fields[3]=p;
            fields[4]=q; fields[5]=e; fields[6]=side; fields[7]=r;
        });
        assertArrayEquals(new long[]{123,-456,789,101112,13,1,2,0}, fields);
        assertEquals(0, buffer.getByte(4));
        assertEquals(0, buffer.getByte(53));
    }

    @Test void roundTripBoundaryValuesAndReuseBothSides() {
        var buffer = new UnsafeBuffer(ByteBuffer.allocateDirect(48));
        for (byte side : new byte[]{1, 2}) {
            codec.encode(buffer, 0, Long.MAX_VALUE, Long.MIN_VALUE + 1, 1, Long.MAX_VALUE,
                    Integer.MAX_VALUE, (byte) 1, side, (short) 0);
            codec.decode(buffer, 0, 48, (s,t,id,p,q,e,actualSide,r) -> {
                assertEquals(Long.MAX_VALUE,s); assertEquals(Long.MIN_VALUE+1,t); assertEquals(1,id);
                assertEquals(Long.MAX_VALUE,p); assertEquals(Integer.MAX_VALUE,q);
                assertEquals(1,e); assertEquals(side,actualSide); assertEquals(0,r);
            });
        }
    }

    @Test void rejectsWrongSchemaTemplateVersionAndBlockLength() {
        var buffer = new UnsafeBuffer(new byte[64]);
        for (int headerOffset : new int[]{0,2,4,6}) {
            valid(buffer, 0);
            buffer.putShort(headerOffset, (short) 99, ByteOrder.BIG_ENDIAN);
            assertThrows(IllegalArgumentException.class, () -> codec.decode(buffer, 0, 48, unexpected));
        }
    }

    @Test void rejectsEveryTruncatedLengthEvenWithLargeBackingBuffer() {
        var buffer = new UnsafeBuffer(new byte[128]);
        valid(buffer, 3);
        for (int length = 0; length < 48; length++) {
            int frameLength = length;
            assertThrows(IllegalArgumentException.class, () -> codec.decode(buffer, 3, frameLength, unexpected));
        }
        assertThrows(IllegalArgumentException.class, () -> codec.decode(buffer, 3, 49, unexpected));
        assertThrows(IllegalArgumentException.class, () -> codec.decode(buffer, -1, 48, unexpected));
        assertThrows(IllegalArgumentException.class, () -> codec.decode(buffer, 100, 48, unexpected));
        assertThrows(IllegalArgumentException.class, () -> codec.decode(buffer, Integer.MAX_VALUE, 48, unexpected));
        assertThrows(IllegalArgumentException.class, () -> codec.decode(buffer, 3, -1, unexpected));
    }

    @Test void rejectsInvalidValuesInEveryFieldBeforeCallingConsumer() {
        var buffer = new UnsafeBuffer(new byte[48]);
        for (int field : new int[]{0,1,2,3,4,5,6,7}) {
            valid(buffer, 0);
            switch (field) {
                case 0 -> buffer.putLong(8, 0, ByteOrder.BIG_ENDIAN);
                case 1 -> buffer.putLong(16, Long.MIN_VALUE, ByteOrder.BIG_ENDIAN);
                case 2 -> buffer.putLong(24, -1, ByteOrder.BIG_ENDIAN);
                case 3 -> buffer.putLong(32, 0, ByteOrder.BIG_ENDIAN);
                case 4 -> buffer.putInt(40, 0, ByteOrder.BIG_ENDIAN);
                case 5 -> buffer.putByte(44, (byte) 2);
                case 6 -> buffer.putByte(45, (byte) 3);
                case 7 -> buffer.putShort(46, (short) 1, ByteOrder.BIG_ENDIAN);
                default -> throw new AssertionError();
            }
            assertThrows(IllegalArgumentException.class, () -> codec.decode(buffer, 0, 48, unexpected));
        }
    }

    @Test void rejectedEncodeLeavesBytesUnchanged() {
        byte[] bytes = new byte[48];
        Arrays.fill(bytes, (byte) 0x5a);
        var buffer = new UnsafeBuffer(bytes);
        byte[] before = bytes.clone();
        long[][] invalid = {{0,1,1,1,1,1,1,0}, {1,Long.MIN_VALUE,1,1,1,1,1,0},
                {1,1,-1,1,1,1,1,0}, {1,1,1,0,1,1,1,0}, {1,1,1,1,0,1,1,0},
                {1,1,1,1,1,2,1,0}, {1,1,1,1,1,1,0,0}, {1,1,1,1,1,1,1,1}};
        for (long[] v : invalid) {
            assertThrows(IllegalArgumentException.class, () -> codec.encode(buffer, 0, v[0], v[1], v[2], v[3],
                    (int)v[4], (byte)v[5], (byte)v[6], (short)v[7]));
            assertArrayEquals(before, bytes);
        }
        assertThrows(IllegalArgumentException.class, () -> valid(buffer, 1));
        assertArrayEquals(before, bytes);
    }

    @Test void generatedFlyweightReflectsOverwriteAndRewrapRatherThanRetainingAnEvent() {
        var buffer = new UnsafeBuffer(new byte[48]);
        valid(buffer, 0);
        var decoder = new MarketEventDecoder().wrap(buffer, 8, 40, 0);
        MarketEventDecoder retainedReference = decoder;
        long copiedSequence = decoder.sequence();
        codec.encode(buffer, 0, 456, 1, 2, 3, 4, (byte)1, (byte)1, (short)0);
        assertEquals(456, retainedReference.sequence()); // same old reference now reads the new event
        assertEquals(123, copiedSequence); // only copied primitive remains stable
        var other = new UnsafeBuffer(new byte[48]);
        codec.encode(other, 0, 999, 1, 2, 3, 4, (byte)1, (byte)2, (short)0);
        assertSame(retainedReference, decoder.wrap(other, 8, 40, 0));
        assertEquals(999, retainedReference.sequence());
    }

    @Test void newDecoderReadsV0AndReturnsNullForFieldAbsentFromWire() {
        var buffer = new UnsafeBuffer(new byte[48]); // deliberately no bytes for the v1 tail
        valid(buffer, 0);
        var header = new MessageHeaderDecoder().wrap(buffer, 0);
        var decoder = new org.hft.sbe.generated.v1.MarketEventDecoder()
                .wrap(buffer, 8, header.blockLength(), header.version());
        assertEquals(123, decoder.sequence()); assertEquals(-456, decoder.timestamp());
        assertEquals(789, decoder.orderId()); assertEquals(101112, decoder.priceTicks());
        assertEquals(13, decoder.quantity()); assertEquals(1, decoder.eventType());
        assertEquals(2, decoder.side()); assertEquals(0, decoder.reserved());
        assertEquals(org.hft.sbe.generated.v1.MarketEventDecoder.sourceIdNullValue(), decoder.sourceId());
        assertEquals(0xffff_ffffL, decoder.sourceId());
        assertEquals(48, decoder.limit());
    }

    @Test void oldDecoderReadsV1AndSkipsAppendedRootFieldUsingActingBlockLength() {
        var buffer = new UnsafeBuffer(new byte[100]);
        var encoder = new org.hft.sbe.generated.v1.MarketEventEncoder();
        encoder.wrapAndApplyHeader(buffer, 0, new org.hft.sbe.generated.v1.MessageHeaderEncoder())
                .sequence(123).timestamp(-456).orderId(789).priceTicks(101112).quantity(13)
                .eventType((byte)1).side((byte)2).reserved((short)0).sourceId(7);
        assertEquals(44, encoder.encodedLength());
        valid(buffer, 52); // adjacent next frame
        var header = new MessageHeaderDecoder().wrap(buffer, 0);
        assertEquals(1, header.version()); assertEquals(44, header.blockLength());
        var decoder = new MarketEventDecoder().wrap(buffer, 8, header.blockLength(), header.version());
        assertEquals(123, decoder.sequence()); assertEquals(-456, decoder.timestamp());
        assertEquals(789, decoder.orderId()); assertEquals(101112, decoder.priceTicks());
        assertEquals(13, decoder.quantity()); assertEquals(1, decoder.eventType());
        assertEquals(2, decoder.side()); assertEquals(0, decoder.reserved());
        assertEquals(52, decoder.limit());
        codec.decode(buffer, decoder.limit(), 48, (s,t,id,p,q,e,side,r) -> assertEquals(123,s));
        var newer = new org.hft.sbe.generated.v1.MarketEventDecoder().wrap(buffer,8,44,1);
        assertEquals(7, newer.sourceId());
        // Strict production-lab v0 boundary deliberately rejects an unnegotiated newer version.
        assertThrows(IllegalArgumentException.class, () -> codec.decode(buffer,0,52,unexpected));
    }

    @Test void runtimeUsesOldAgronaWithoutGenerator() {
        assertTrue(UnsafeBuffer.class.getProtectionDomain().getCodeSource().getLocation().toString().contains("agrona-2.4.0.jar"));
        assertThrows(ClassNotFoundException.class, () -> Class.forName("uk.co.real_logic.sbe.SbeTool"));
    }

    @Test @Timeout(20) void aeronIpcDeliversSbeEventsWithoutPerEventDto() throws Exception {
        assertEquals(10_000, SbeIpcSmoke.run(10_000));
    }
}
