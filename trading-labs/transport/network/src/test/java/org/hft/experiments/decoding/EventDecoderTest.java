package org.hft.experiments.decoding;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Random;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EventDecoderTest {
    @Test void allFieldsAtUnalignedOffsetsAndSignedBoundaries() {
        var random = new Random(01501);
        for (boolean direct : new boolean[]{false, true}) {
            var buffer = direct ? ByteBuffer.allocateDirect(87) : ByteBuffer.allocate(87);
            var primitive = new PrimitiveEventDecoder();
            var flyweight = new FlyweightEventDecoder();
            for (int i = 0; i < 1024; i++) {
                long seq = i == 0 ? Long.MIN_VALUE : random.nextLong();
                long time = i == 0 ? Long.MAX_VALUE : random.nextLong();
                long id = random.nextLong(), price = random.nextLong();
                int qty = i == 0 ? Integer.MIN_VALUE : random.nextInt();
                byte type = (byte) random.nextInt(), side = (byte) random.nextInt();
                short reserved = (short) random.nextInt();
                int offset = i % 2 == 0 ? 3 : 47;
                // Independent wire fixture, not Event40.encode.
                buffer.position(offset);
                buffer.putLong(seq).putLong(time).putLong(id).putLong(price).putInt(qty)
                        .put(type).put(side).putShort(reserved);
                buffer.position(1);
                primitive.decode(buffer, offset);
                assertSame(flyweight, flyweight.wrap(buffer, offset));
                assertArrayEquals(new long[]{seq, time, id, price, qty, type, side, reserved},
                        new long[]{primitive.sequence(), primitive.timestamp(), primitive.orderId(),
                                primitive.priceTicks(), primitive.quantity(), primitive.eventType(),
                                primitive.side(), primitive.reserved()});
                assertArrayEquals(new long[]{seq, time, id, price, qty, type, side, reserved},
                        new long[]{flyweight.sequence(), flyweight.timestamp(), flyweight.orderId(),
                                flyweight.priceTicks(), flyweight.quantity(), flyweight.eventType(),
                                flyweight.side(), flyweight.reserved()});
                assertEquals(1, buffer.position());
                assertEquals(87, buffer.limit());
            }
        }
    }

    @Test void frameChecksRespectLimitAndFailedDecodePreservesPreviousState() {
        var b = ByteBuffer.allocate(80);
        Event40.encode(b, 0, 1, 2, 3, 4, 5, (byte) 1, (byte) 2, (short) 0);
        var p = new PrimitiveEventDecoder();
        var f = new FlyweightEventDecoder();
        p.decode(b, 0);
        f.wrap(b, 0);
        for (int offset : new int[]{-1, 41, Integer.MAX_VALUE}) {
            assertThrows(IndexOutOfBoundsException.class, () -> p.decode(b, offset));
            assertThrows(IndexOutOfBoundsException.class, () -> f.wrap(b, offset));
        }
        b.limit(39);
        assertThrows(IndexOutOfBoundsException.class, () -> p.decode(b, 0));
        assertThrows(IndexOutOfBoundsException.class, () -> f.wrap(b, 0));
        b.limit(80);
        assertThrows(NullPointerException.class, () -> p.decode(null, 0));
        assertThrows(NullPointerException.class, () -> f.wrap(null, 0));
        var little = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN);
        assertThrows(IllegalArgumentException.class, () -> p.decode(little, 0));
        assertThrows(IllegalArgumentException.class, () -> f.wrap(little, 0));
        assertEquals(3, p.orderId());
        assertEquals(3, f.orderId());
    }

    @Test void flyweightBorrowsBytesWhereasPrimitiveDecoderCopiesThem() {
        var b = ByteBuffer.allocateDirect(80);
        Event40.encode(b, 0, 1, 2, 3, 4, 5, (byte) 1, (byte) 2, (short) 0);
        Event40.encode(b, 40, 6, 7, 8, 9, 10, (byte) 1, (byte) 1, (short) 0);
        var p = new PrimitiveEventDecoder();
        var f = new FlyweightEventDecoder();
        p.decode(b, 0);
        f.wrap(b, 0);
        b.putLong(16, 99);
        assertEquals(3, p.orderId());
        assertEquals(99, f.orderId());
        f.wrap(b, 40);
        assertEquals(8, f.orderId());
        var encoded = ByteBuffer.allocate(40);
        Event40.encode(encoded, 0, 0x0102030405060708L, 2, 3, 4, 5, (byte) 1, (byte) 2, (short) 0);
        assertEquals(1, encoded.get(0));
        assertEquals(8, encoded.get(7));
        assertEquals(0, encoded.position());
    }
}
