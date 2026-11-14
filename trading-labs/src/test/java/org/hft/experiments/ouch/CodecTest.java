package org.hft.experiments.ouch;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import static org.hft.experiments.ouch.Golden.*;
import static org.junit.jupiter.api.Assertions.*;

class CodecTest {
    private final Ouch50Encoder encoder = new Ouch50Encoder();
    private final Ouch50Decoder decoder = new Ouch50Decoder();

    @Test void enterCancelReplaceMatchIndependentGoldenBytes() {
        assertEquals(bytes(O), encoder.encode(new Ouch50Encoder.Enter(101, 'B', 100, "TEST", 2505000,
                '0', 'Y', 'P', 'N', 'N', "N1")));
        assertEquals(bytes(X), encoder.encode(new Ouch50Encoder.Cancel(101, 0)));
        assertEquals(bytes(REQUEST_U), encoder.encode(new Ouch50Encoder.Replace(101, 102, 120, 2505000,
                '0', 'Y', 'N', "R1")));
        assertEquals(47, bytes(O).remaining()); assertEquals(40, bytes(REQUEST_U).remaining());
        assertEquals(11, bytes(X).remaining());
    }

    @Test void allOutboundGoldenFieldsDecodeExactly() {
        var expectedTerms = new Ouch50Decoder.Terms('B', 100, "TEST    ", 2505000, '0', 'Y', 1001,
                'P', 'N', 'N', 'L', "N1            ");
        assertEquals(new Ouch50Decoder.Acknowledged('A', 1, 0, 101, expectedTerms), decoder.decode(bytes(A)));
        var replacedTerms = new Ouch50Decoder.Terms('B', 80, "TEST    ", 2505000, '0', 'Y', 1002,
                'P', 'N', 'N', 'L', "R1            ");
        assertEquals(new Ouch50Decoder.Acknowledged('U', 3, 101, 102, replacedTerms), decoder.decode(bytes(U)));
        assertEquals(new Ouch50Decoder.Executed(2, 101, 40, 2505000, 'R', 501), decoder.decode(bytes(E40)));
        assertEquals(new Ouch50Decoder.Canceled(4, 101, 40, 'U'), decoder.decode(bytes(C40)));
        assertEquals(new Ouch50Decoder.Rejected(5, 101, 0x13, "N1            "), decoder.decode(bytes(J)));
        assertEquals(new Ouch50Decoder.CancelPending(3, 101), decoder.decode(bytes(P)));
        assertEquals(new Ouch50Decoder.CancelReject(3, 101), decoder.decode(bytes(I)));
        assertEquals(new Ouch50Decoder.BrokenTrade(5, 101, 502, 'E', "N1            "), decoder.decode(bytes(B)));
    }

    @Test void everyTruncationAndExtraByteIsRejectedExceptDocumentedOmittedAppendageLength() {
        for (String source : List.of(A, U, E40, C40, J, P, I, B)) {
            var full = bytes(source);
            boolean optional = source.equals(C40) || source.equals(J) || source.equals(P) || source.equals(I) || source.equals(B);
            for (int length = 0; length < full.limit(); length++) {
                var truncated = full.duplicate().limit(length);
                if (optional && length == full.limit() - 2) assertEquals(decoder.decode(full), decoder.decode(truncated));
                else assertThrows(IllegalArgumentException.class, () -> decoder.decode(truncated));
            }
            var extra = ByteBuffer.allocate(full.limit() + 1).put(full.duplicate()).put((byte) 0).flip();
            assertThrows(IllegalArgumentException.class, () -> decoder.decode(extra));
        }
    }

    @Test void malformedOrUnsupportedAppendagesNeverSlipThrough() {
        for (String source : List.of(A, U, E40, C40, J, P, I, B)) {
            var missing = bytes(source).putShort(bytes(source).limit() - 2, (short) 0xffff);
            assertThrows(IllegalArgumentException.class, () -> decoder.decode(missing));
            var full = bytes(source);
            var append = ByteBuffer.allocate(full.limit() + 3).put(full).put(new byte[]{2, 28, 1}).flip();
            append.putShort(full.limit() - 2, (short) 3); // Valid TLV, deliberately unsupported UserRefIdx.
            assertThrows(IllegalArgumentException.class, () -> decoder.decode(append));
            append.put(full.limit(), (byte) 10); // Malformed TLV also rejected.
            assertThrows(IllegalArgumentException.class, () -> decoder.decode(append));
        }
    }

    @Test void enumsAlphaAndTimestampAreStrict() {
        for (int offset : List.of(13, 34, 35, 44, 45, 46, 47)) {
            assertThrows(IllegalArgumentException.class, () -> decoder.decode(character(A, offset, '?')));
        }
        for (var invalid : List.of(character(E40, 25, '?'), character(C40, 17, '?'), character(B, 21, '?'),
                bytes(J).putShort(13, (short) 0xffff), bytes(A).putLong(1, -1),
                bytes(A).put(18, (byte) 0x80), character(A, 48, '!'), integer(A, 9, 0), character(A, 0, '?'))) {
            assertThrows(IllegalArgumentException.class, () -> decoder.decode(invalid));
        }
    }

    @Test void uint32WidensAndUint64PreservesBitsAcrossSignedBoundary() {
        var raw = integer(E40, 9, 0xffff_ffffL).putInt(13, -1).putLong(17, -1).putLong(26, Long.MIN_VALUE);
        var execution = (Ouch50Decoder.Executed) decoder.decode(raw);
        assertEquals(0xffff_ffffL, execution.userRefNum());
        assertEquals(0xffff_ffffL, execution.quantity());
        assertEquals(-1L, execution.price()); assertEquals(Long.MIN_VALUE, execution.matchNumber());
        var terms = ((Ouch50Decoder.Acknowledged) decoder.decode(bytes(A).putLong(36, -1))).terms();
        assertEquals(-1L, terms.orderReference());
        var request = encoder.encode(new Ouch50Encoder.Cancel(0xffff_ffffL, 0xffff_ffffL));
        assertEquals(-1, request.getInt(1)); assertEquals(-1, request.getInt(5));
        var enter = encoder.encode(new Ouch50Encoder.Enter(0x8000_0000L, 'S', 1, "TEST", -1,
                '0', 'N', 'A', 'Y', 'N', "N2"));
        assertEquals(Integer.MIN_VALUE, enter.getInt(1)); assertEquals(-1L, enter.getLong(18));
    }

    @Test void littleEndianReadOnlyDirectAndOffsetInputsPreserveCallerState() {
        var full = bytes(A);
        var direct = ByteBuffer.allocateDirect(full.limit() + 7).order(ByteOrder.LITTLE_ENDIAN);
        direct.position(3); direct.put(full).limit(3 + full.limit()).position(3);
        var readOnly = direct.asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN);
        int position = readOnly.position(), limit = readOnly.limit();
        var decoded = decoder.decode(readOnly);
        assertEquals(decoder.decode(bytes(A)), decoded);
        assertEquals(position, readOnly.position()); assertEquals(limit, readOnly.limit());
        assertEquals(ByteOrder.LITTLE_ENDIAN, readOnly.order());
        assertEquals(decoded, decoder.decode(readOnly, 3, full.limit()));
        direct.put(3 + 13, (byte) 'S');
        assertEquals('B', ((Ouch50Decoder.Acknowledged) decoded).terms().side());
        assertThrows(IllegalArgumentException.class, () -> decoder.decode(readOnly, 3, full.limit() + 1));
        assertThrows(IllegalArgumentException.class, () -> decoder.decode(readOnly, -1, 1));
    }

    @Test void invalidRequestsFailBeforeEncodingAndReferenceWrapIsImpossible() {
        for (var invalid : List.of(new Ouch50Encoder.Cancel(0, 0), new Ouch50Encoder.Cancel(-1, 0),
                new Ouch50Encoder.Cancel(0x1_0000_0000L, 0), new Ouch50Encoder.Cancel(1, -1),
                new Ouch50Encoder.Replace(102, 101, 100, 1, '0', 'Y', 'N', "R1"),
                new Ouch50Encoder.Enter(1, '?', 1, "TEST", 1, '0', 'Y', 'P', 'N', 'N', "N1"),
                new Ouch50Encoder.Enter(1, 'B', 1000000, "TEST", 1, '0', 'Y', 'P', 'N', 'N', "N1"),
                new Ouch50Encoder.Enter(1, 'B', 1, "TOOLONGSYMBOL", 1, '0', 'Y', 'P', 'N', 'N', "N1"),
                new Ouch50Encoder.Enter(1, 'B', 1, "TEST", 1, '6', 'Y', 'P', 'N', 'N', "N1"),
                new Ouch50Encoder.Enter(1, 'B', 1, "TEST", 1, '0', 'Y', 'P', 'N', 'N', "BAD!"))) {
            assertThrows(IllegalArgumentException.class, () -> encoder.encode(invalid));
        }
    }
}
