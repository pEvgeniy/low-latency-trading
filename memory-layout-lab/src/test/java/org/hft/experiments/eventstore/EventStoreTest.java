package org.hft.experiments.eventstore;

import java.util.Random;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.function.IntFunction;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import static org.junit.jupiter.api.Assertions.*;

class EventStoreTest {
    static Stream<IntFunction<EventStore>> stores() {
        return Stream.of(ObjectEventStore::new, PrimitiveEventStore::new,
                HeapPackedEventStore::new, DirectEventStore::new);
    }

    @ParameterizedTest @MethodSource("stores")
    void fieldsRoundTripAndOverwriteWithoutChangingNeighbours(IntFunction<EventStore> factory) {
        EventStore store = factory.apply(257);
        for (int i = 0; i < 257; i++) assertFields(store, i, 0, 0, 0, (byte) 0);
        long[][] expected = new long[257][4];
        Random random = new Random(20261103);
        for (int n = 0; n < 10000; n++) {
            int i = random.nextInt(257);
            long id = random.nextLong(), price = random.nextLong(), quantity = random.nextLong();
            byte type = (byte) random.nextInt();
            store.put(i, id, price, quantity, type);
            expected[i] = new long[]{id, price, quantity, type};
        }
        for (int i = 0; i < 257; i++) {
            long[] e = expected[i];
            assertFields(store, i, e[0], e[1], e[2], (byte) e[3]);
        }
        for (int i : new int[]{0, 256}) {
            store.put(i, Long.MIN_VALUE, Long.MAX_VALUE, -1, Byte.MIN_VALUE);
            assertFields(store, i, Long.MIN_VALUE, Long.MAX_VALUE, -1, Byte.MIN_VALUE);
            store.put(i, Long.MAX_VALUE, Long.MIN_VALUE, 0, Byte.MAX_VALUE);
            assertFields(store, i, Long.MAX_VALUE, Long.MIN_VALUE, 0, Byte.MAX_VALUE);
        }
    }

    @ParameterizedTest @MethodSource("stores")
    void boundsAndFailedWrites(IntFunction<EventStore> factory) {
        assertThrows(IllegalArgumentException.class, () -> factory.apply(-1));
        EventStore store = factory.apply(1);
        store.put(0, 1, 2, 3, (byte) 4);
        for (int i : new int[]{-1, 1, Integer.MIN_VALUE, Integer.MAX_VALUE, 134217728}) {
            assertThrows(IndexOutOfBoundsException.class, () -> store.put(i, 9, 9, 9, (byte) 9));
            assertThrows(IndexOutOfBoundsException.class, () -> store.orderId(i));
            assertThrows(IndexOutOfBoundsException.class, () -> store.priceTicks(i));
            assertThrows(IndexOutOfBoundsException.class, () -> store.quantity(i));
            assertThrows(IndexOutOfBoundsException.class, () -> store.type(i));
            assertFields(store, 0, 1, 2, 3, (byte) 4);
        }
        EventStore empty = factory.apply(0);
        assertThrows(IndexOutOfBoundsException.class, () -> empty.put(0, 0, 0, 0, (byte) 0));
        assertThrows(IndexOutOfBoundsException.class, () -> empty.orderId(0));
        assertThrows(IndexOutOfBoundsException.class, () -> empty.priceTicks(0));
        assertThrows(IndexOutOfBoundsException.class, () -> empty.quantity(0));
        assertThrows(IndexOutOfBoundsException.class, () -> empty.type(0));
    }

    @Test void packedSizeOverflowCheckedBeforeAllocation() {
        int max = Integer.MAX_VALUE / 32;
        assertEquals(2147483616, PackedEventStore.storageBytes(max));
        assertEquals(0, PackedEventStore.storageBytes(0));
        assertThrows(ArithmeticException.class, () -> new HeapPackedEventStore(max + 1));
        assertThrows(ArithmeticException.class, () -> new DirectEventStore(max + 1));
        assertThrows(ArithmeticException.class, () -> PackedEventStore.storageBytes(Integer.MAX_VALUE));
    }

    @Test void packedLayoutAndByteOrder() throws ReflectiveOperationException {
        var field = PackedEventStore.class.getDeclaredField("buffer");
        field.setAccessible(true);
        for (PackedEventStore store : new PackedEventStore[]{
                new HeapPackedEventStore(2), new DirectEventStore(2)}) {
            ByteBuffer buffer = (ByteBuffer) field.get(store);
            assertEquals(64, buffer.capacity());
            assertEquals(ByteOrder.LITTLE_ENDIAN, buffer.order());
            assertEquals(store instanceof DirectEventStore, buffer.isDirect());
            store.put(1, 0x0102030405060708L, -17, Long.MAX_VALUE, (byte) 127);
            assertEquals(8, buffer.get(32));
            assertEquals(1, buffer.get(39));
            assertEquals(-17, buffer.getLong(40));
            assertEquals(Long.MAX_VALUE, buffer.getLong(48));
            assertEquals(127, buffer.get(56));
            for (int i = 57; i < 64; i++) assertEquals(0, buffer.get(i));
            assertEquals(0, buffer.position());
            assertEquals(64, buffer.limit());
            assertFields(store, 0, 0, 0, 0, (byte) 0);
        }
    }

    private static void assertFields(EventStore store, int i, long id, long price, long quantity, byte type) {
        assertEquals(id, store.orderId(i));
        assertEquals(price, store.priceTicks(i));
        assertEquals(quantity, store.quantity(i));
        assertEquals(type, store.type(i));
    }
}
