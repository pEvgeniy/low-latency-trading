package org.hft.experiments.matching;

import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.hft.experiments.matching.MatchingOrder.Side.SELL;
import static org.junit.jupiter.api.Assertions.*;

class AllocationPolicyTest {
    private final AllocationPolicy proRata = new ProRataAllocationPolicy(), fifo = new FifoAllocationPolicy();

    static MatchingEngineSnapshot.Level level(long price, long... quantities) {
        var orders = new ArrayList<MatchingOrder>(); long sum = 0;
        for (int i = 0; i < quantities.length; i++) {
            long qty = quantities[i]; sum = Math.addExact(sum, qty);
            orders.add(new MatchingOrder(i + 1, "S", "N" + i, "N" + i, SELL, price, qty, 0, qty, i + 1));
        }
        return new MatchingEngineSnapshot.Level(price, sum, orders);
    }
    static List<Long> quantities(AllocationResult result) { return result.allocations().stream().map(AllocationResult.Allocation::quantity).toList(); }

    @Test void required37Has12_18_7VersusFifo30_7_0() {
        var level = level(101, 30, 50, 20);
        assertEquals(List.of(12L, 18L, 7L), quantities(proRata.allocate(level, 37)));
        assertEquals(List.of(30L, 7L, 0L), quantities(fifo.allocate(level, 37)));
    }

    @Test void fullAndExcessiveIncomingUseOnlyLevelTotal() {
        var level = level(101, 30, 50, 20);
        for (var policy : List.of(proRata, fifo)) for (long incoming : new long[]{100, 150})
            assertEquals(List.of(30L, 50L, 20L), quantities(policy.allocate(level, incoming)));
    }

    @Test void residualGoesOneUnitPerFifoOrderRatherThanLargestFractionOrOneOrderTakingItAll() {
        assertEquals(List.of(1L, 0L, 0L), quantities(proRata.allocate(level(101, 1, 100, 100), 1)));
        assertEquals(List.of(1L, 1L, 0L), quantities(proRata.allocate(level(101, 1, 1, 1), 2)));
        assertEquals(List.of(3L, 1L, 0L), quantities(proRata.allocate(level(101, 5, 3, 1), 4)));
    }

    @Test void usesRemainingNotOriginalTotalAfterPriorFills() {
        var orders = List.of(new MatchingOrder(1, "S", "N1", "N1", SELL, 101, 100, 70, 30, 1),
                new MatchingOrder(2, "S", "N2", "N2", SELL, 101, 100, 50, 50, 2),
                new MatchingOrder(3, "S", "N3", "N3", SELL, 101, 100, 80, 20, 3));
        assertEquals(List.of(12L, 18L, 7L), quantities(proRata.allocate(new MatchingEngineSnapshot.Level(101, 100, orders), 37)));
    }

    @Test void rejectsInvalidQuantitiesAndMalformedSourceSnapshots() {
        var good = level(101, 30, 50, 20);
        for (var policy : List.of(proRata, fifo)) {
            assertThrows(IllegalArgumentException.class, () -> policy.allocate(good, 0));
            assertThrows(IllegalArgumentException.class, () -> policy.allocate(good, -1));
            assertThrows(NullPointerException.class, () -> policy.allocate(null, 1));
            assertThrows(IllegalArgumentException.class, () -> policy.allocate(new MatchingEngineSnapshot.Level(101, 0, List.of()), 1));
            assertThrows(IllegalArgumentException.class, () -> policy.allocate(new MatchingEngineSnapshot.Level(101, 99, good.orders()), 1));
            assertThrows(IllegalArgumentException.class, () -> policy.allocate(new MatchingEngineSnapshot.Level(102, 100, good.orders()), 1));
            assertThrows(IllegalArgumentException.class, () -> policy.allocate(new MatchingEngineSnapshot.Level(101, 100, good.orders().reversed()), 1));
            assertThrows(IllegalArgumentException.class, () -> policy.allocate(new MatchingEngineSnapshot.Level(101, 60, List.of(good.orders().getFirst(), good.orders().getFirst())), 1));
        }
        assertThrows(IllegalArgumentException.class, () -> new AllocationResult.Allocation(1, -1));
    }

    @Test void overflowIsExplicitButFullLevelWithHugeQuantitiesIsSafe() {
        var level = level(101, Long.MAX_VALUE / 2, Long.MAX_VALUE / 2);
        assertThrows(ArithmeticException.class, () -> proRata.allocate(level, 3));
        assertEquals(List.of(Long.MAX_VALUE / 2, Long.MAX_VALUE / 2), quantities(proRata.allocate(level, Long.MAX_VALUE)));
        assertEquals(List.of(3L, 0L), quantities(fifo.allocate(level, 3)));
        // Exact product boundary remains supported (no floating-point rounding).
        assertEquals(List.of(3_037_000_499L, 0L), quantities(proRata.allocate(level(101, 3_037_000_499L, 1), 3_037_000_499L)));
    }

    @Test void independentBigIntegerOracleChecks3000DeterministicLevelsIncludingOverflowDomain() {
        var random = new Random(2302); int accepted = 0, overflow = 0;
        for (int trial = 0; trial < 3000; trial++) {
            var sizes = new long[1 + random.nextInt(40)];
            for (int i = 0; i < sizes.length; i++) sizes[i] = 1 + random.nextLong(trial % 3 == 0 ? 10_000_000_000L : 1_000_000L);
            var level = level(1 + random.nextInt(10_000), sizes);
            long incoming = 1 + random.nextLong(Math.multiplyExact(level.totalQuantity(), 2));
            var expected = oracle(level, incoming);
            long match = Math.min(incoming, level.totalQuantity());
            boolean overflows = match != level.totalQuantity() && level.orders().stream().anyMatch(o ->
                    BigInteger.valueOf(o.remainingQuantity()).multiply(BigInteger.valueOf(match)).compareTo(BigInteger.valueOf(Long.MAX_VALUE)) > 0);
            if (overflows) { assertThrows(ArithmeticException.class, () -> proRata.allocate(level, incoming)); overflow++; }
            else {
                var result = proRata.allocate(level, incoming); assertEquals(expected, quantities(result));
                long sum = 0;
                for (int i = 0; i < sizes.length; i++) {
                    var a = result.allocations().get(i); assertEquals(i + 1, a.orderId());
                    assertTrue(a.quantity() >= 0 && a.quantity() <= sizes[i]); sum = Math.addExact(sum, a.quantity());
                }
                assertEquals(match, sum); assertEquals(result, proRata.allocate(level, incoming)); accepted++;
            }
        }
        assertTrue(accepted > 1000); assertTrue(overflow > 100);
    }

    /** Independent arithmetic: sum source quantities, divide exact BigInteger products,
     * and add one to the first R entries. Uses no production allocation/validation helper. */
    static List<Long> oracle(MatchingEngineSnapshot.Level level, long incoming) {
        var total = level.orders().stream().map(o -> BigInteger.valueOf(o.remainingQuantity())).reduce(BigInteger.ZERO, BigInteger::add);
        var match = BigInteger.valueOf(incoming).min(total);
        var base = level.orders().stream().map(o -> BigInteger.valueOf(o.remainingQuantity()).multiply(match).divide(total)).toList();
        int residual = match.subtract(base.stream().reduce(BigInteger.ZERO, BigInteger::add)).intValueExact();
        var result = new ArrayList<Long>();
        for (int i = 0; i < base.size(); i++) result.add(base.get(i).add(i < residual ? BigInteger.ONE : BigInteger.ZERO).longValueExact());
        return result;
    }

    @Test void inputsAndResultsAreDetachedImmutableValues() {
        var level = level(101, 30, 50, 20); var before = level.orders(); var result = proRata.allocate(level, 37);
        assertEquals(before, level.orders());
        assertThrows(UnsupportedOperationException.class, () -> result.allocations().clear());
        var mutable = new ArrayList<>(result.allocations()); var copy = new AllocationResult(mutable); mutable.clear();
        assertEquals(result, copy);
    }
}
