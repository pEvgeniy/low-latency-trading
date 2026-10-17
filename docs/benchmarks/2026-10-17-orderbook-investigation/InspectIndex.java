import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import org.hft.orderbook.BookEvent;
import org.hft.orderbook.OrderBook;

/** Standalone structural diagnostic, never loaded into timed forks. No production mutation changes. */
public class InspectIndex {
    public static void main(String[] args) throws Exception {
        Class<?> fixtureType = Class.forName("org.hft.benchmarks.OrderBookScenarioBenchmark");
        Object fixture = fixtureType.getConstructor().newInstance();
        fixtureType.getMethod("setup").invoke(fixture);
        OrderBook book = (OrderBook) field(fixtureType, "book").get(fixture);
        BookEvent[] events = (BookEvent[]) field(fixtureType, "churn").get(fixture);
        long[] queries = (long[]) field(fixtureType, "queries").get(fixture);
        Object index = field(OrderBook.class, "levelsByOrderId").get(book);
        boolean primitive = index.getClass().getName().endsWith("Long2ObjectOpenHashMap");
        Field table = field(index.getClass(), primitive ? "key" : "table");
        Object initialArray = table.get(index);
        int capacity = primitive ? Array.getLength(initialArray) - 1 : Array.getLength(initialArray);
        System.out.println("index=" + index.getClass().getName());
        System.out.println("slots=" + capacity);
        System.out.println("active=10000");
        System.out.println("occupancy=" + 10000.0 / capacity);
        System.out.println("loadFactor=" + field(index.getClass(), primitive ? "f" : "loadFactor").get(index));
        System.out.println("resizeThreshold=" + field(index.getClass(), primitive ? "maxFill" : "threshold").get(index));
        Method mix = primitive ? Class.forName("it.unimi.dsi.fastutil.HashCommon").getMethod("mix", long.class) : null;
        if (!primitive) {
            int occupied = 0, maxChain = 0;
            for (Object head : (Object[]) initialArray) {
                int length = 0;
                for (Object node = head; node != null; node = field(node.getClass(), "next").get(node)) length++;
                if (length > 0) occupied++;
                maxChain = Math.max(maxChain, length);
            }
            System.out.println("occupiedBuckets=" + occupied);
            System.out.println("maxBucketChain=" + maxChain);
        }
        if (primitive) {
            long[] keys = (long[]) initialArray;
            long hitProbes = 0, missProbes = 0;
            int maxHit = 0, maxMiss = 0;
            for (long id : queries) {
                int probes = probes(keys, id, mix);
                if (id <= 10000) { hitProbes += probes; maxHit = Math.max(maxHit, probes); }
                else { missProbes += probes; maxMiss = Math.max(maxMiss, probes); }
            }
            System.out.println("lookupHitMeanSlots=" + hitProbes / 500.0);
            System.out.println("lookupHitMaxSlots=" + maxHit);
            System.out.println("lookupMissMeanSlots=" + missProbes / 500.0);
            System.out.println("lookupMissMaxSlots=" + maxMiss);
        }
        int arrayChanges = 0, maxDeleteScan = 0, changedSlotsAfterPair = 0;
        long deleteScans = 0;
        Object previousArray = initialArray;
        for (int i = 0; i < events.length; i += 2) {
            long[] before = primitive ? ((long[]) table.get(index)).clone() : null;
            book.apply(events[i]);
            Object currentArray = table.get(index);
            if (currentArray != previousArray) arrayChanges++;
            previousArray = currentArray;
            if (primitive) {
                long[] keys = (long[]) currentArray;
                long id = ((BookEvent.Delete) events[i + 1]).orderId();
                int mask = keys.length - 2;
                int slot = ((Long) mix.invoke(null, id)).intValue() & mask;
                while (keys[slot] != id) slot = (slot + 1) & mask;
                int scan = 1;
                // Occupied successors visited by shiftKeys plus the terminating empty slot.
                while (keys[(slot = (slot + 1) & mask)] != 0) scan++;
                deleteScans += scan;
                maxDeleteScan = Math.max(maxDeleteScan, scan);
            }
            book.apply(events[i + 1]);
            currentArray = table.get(index);
            if (currentArray != previousArray) arrayChanges++;
            previousArray = currentArray;
            if (primitive) {
                long[] after = (long[]) currentArray;
                for (int slot = 0; slot < before.length; slot++) {
                    if (before[slot] != after[slot]) changedSlotsAfterPair++;
                }
            }
        }
        System.out.println("backingArrayChangesDuringBatch=" + arrayChanges);
        if (primitive) {
            System.out.println("deleteSuccessorScanMeanSlots=" + deleteScans / 500.0);
            System.out.println("deleteSuccessorScanMaxSlots=" + maxDeleteScan);
            System.out.println("changedKeySlotsAfterPairs=" + changedSlotsAfterPair);
        }
        fixtureType.getMethod("verifyBaseline").invoke(fixture);
        System.out.println("baselineVerified=true");
    }

    private static int probes(long[] keys, long id, Method mix) throws Exception {
        int mask = keys.length - 2;
        int slot = ((Long) mix.invoke(null, id)).intValue() & mask;
        int count = 1;
        while (keys[slot] != 0 && keys[slot] != id) { count++; slot = (slot + 1) & mask; }
        return count;
    }

    private static Field field(Class<?> type, String name) throws Exception {
        while (type != null) {
            try {
                Field result = type.getDeclaredField(name);
                result.setAccessible(true);
                return result;
            } catch (NoSuchFieldException ignored) { type = type.getSuperclass(); }
        }
        throw new NoSuchFieldException(name);
    }
}
