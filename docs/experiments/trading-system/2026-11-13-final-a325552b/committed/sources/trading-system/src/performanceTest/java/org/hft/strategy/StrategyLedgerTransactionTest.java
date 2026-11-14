package org.hft.strategy;

import org.hft.orders.*;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.SplittableRandom;
import static org.junit.jupiter.api.Assertions.*;

class StrategyLedgerTransactionTest {
    private OrderUpdate fill(String id, OwnOrder.Side side, long qty, long price) {
        return new OrderUpdate(id, OrderUpdate.Kind.FILL, "order", "", "ME1", "TEST", side, qty, BigDecimal.valueOf(price), false);
    }
    private StrategySnapshot snapshot(StrategyLedger ledger) { return ledger.snapshot(0, 0, 0); }

    @Test void preparationDiscardForeignAndStalePlansDoNotPublishOrConsumeIds() {
        var ledger = new StrategyLedger(); ledger.market(200);
        var before = snapshot(ledger); var event = fill("first", OwnOrder.Side.BUY, 2, 100);
        var discarded = ledger.prepareFill(event); var copy = ledger.copy();
        assertEquals(2, discarded.position()); assertEquals(before, snapshot(ledger));
        assertTrue(ledger.fills.isEmpty()); assertTrue(ledger.awaitingMarkout.isEmpty());
        assertThrows(IllegalArgumentException.class, () -> copy.commitFill(discarded));
        assertEquals(before, snapshot(copy));
        ledger.commitFill(ledger.prepareFill(event));
        assertEquals(before, snapshot(copy)); assertTrue(copy.fills.isEmpty());
        assertEquals(1, ledger.fills.size()); assertEquals(1, ledger.awaitingMarkout.size());
        assertNull(ledger.prepareFill(event));
        assertThrows(IllegalStateException.class, () -> ledger.commitFill(discarded));
        var second = ledger.prepareFill(fill("second", OwnOrder.Side.SELL, 1, 100));
        ledger.market(200); var marked = snapshot(ledger);
        assertThrows(IllegalStateException.class, () -> ledger.commitFill(second));
        assertEquals(marked, snapshot(ledger)); assertFalse(ledger.fills.containsKey("second"));
        assertTrue(ledger.fill(fill("second", OwnOrder.Side.SELL, 1, 100)));
        assertThrows(IllegalArgumentException.class, () -> ledger.prepareFill(fill("first", OwnOrder.Side.BUY, 1, 100)));
    }

    @Test void mixedStreamMatchesIndependentBigIntegerAccountingAndMarkoutModel() {
        var ledger = new StrategyLedger(); ledger.market(200); var random = new SplittableRandom(2402);
        BigInteger cash = BigInteger.ZERO, position = BigInteger.ZERO, buys = BigInteger.ZERO, sells = BigInteger.ZERO;
        long negative = 0, mid = 200; var pending = new ArrayList<OrderUpdate>();
        for (int i = 0; i < 1200; i++) {
            var side = random.nextBoolean() ? OwnOrder.Side.BUY : OwnOrder.Side.SELL;
            long qty = random.nextInt(1, 6), price = random.nextInt(90, 111);
            var event = fill("F" + i, side, qty, price);
            assertTrue(ledger.fill(event)); pending.add(event);
            var quantity = BigInteger.valueOf(qty); var value = quantity.multiply(BigInteger.valueOf(price)).multiply(BigInteger.TWO);
            if (side == OwnOrder.Side.BUY) { cash = cash.subtract(value); position = position.add(quantity); buys = buys.add(quantity); }
            else { cash = cash.add(value); position = position.subtract(quantity); sells = sells.add(quantity); }
            if (i % 11 == 0) assertFalse(ledger.fill(event));
            if (i % 7 == 0) {
                mid = random.nextInt(180, 221);
                for (var p : pending) if (p.side() == OwnOrder.Side.BUY ? mid < 2*p.price().longValueExact() : mid > 2*p.price().longValueExact()) negative++;
                ledger.market(mid); pending.clear();
            }
            assertEquals(new StrategySnapshot(cash.longValueExact(), position.longValueExact(), mid,
                    cash.add(position.multiply(BigInteger.valueOf(mid))).longValueExact(), buys.longValueExact(), sells.longValueExact(),
                    i + 1, 0, 0, 0, negative), snapshot(ledger));
            assertEquals(pending, ledger.awaitingMarkout);
        }
    }

    @Test void pendingMarkoutsSurviveFillsAndForksUntilExactlyTheNextMarket() {
        var ledger = new StrategyLedger(); ledger.market(200);
        for (int i = 0; i < 64; i++) assertTrue(ledger.fill(fill("F" + i, (i & 1) == 0 ? OwnOrder.Side.BUY : OwnOrder.Side.SELL, 3, 100)));
        assertEquals(64, ledger.awaitingMarkout.size()); assertEquals(0, snapshot(ledger).negativeMarkouts());
        var fork = ledger.copy(); ledger.market(190);
        assertEquals(32, snapshot(ledger).negativeMarkouts()); assertTrue(ledger.awaitingMarkout.isEmpty());
        assertEquals(64, fork.awaitingMarkout.size()); assertEquals(0, snapshot(fork).negativeMarkouts());
        assertFalse(ledger.fill(fill("F0", OwnOrder.Side.BUY, 3, 100))); ledger.market(210);
        assertEquals(32, snapshot(ledger).negativeMarkouts()); // No double markout after duplicate or second market.
        fork.market(220); assertEquals(32, snapshot(fork).negativeMarkouts());
        assertTrue(ledger.fill(fill("new-sell", OwnOrder.Side.SELL, 1, 100))); assertEquals(1, ledger.awaitingMarkout.size());
        ledger.market(220); assertEquals(33, snapshot(ledger).negativeMarkouts());
        assertEquals(64, fork.fills.size()); assertEquals(65, ledger.fills.size());
    }

    @Test void lateFillArithmeticAndMarketOverflowDoNotConsumeHistoryOrPendingMarkouts() {
        var ledger = new StrategyLedger(); assertTrue(ledger.fill(fill("first", OwnOrder.Side.BUY, 1, 1)));
        ledger.market(Long.MAX_VALUE); var before = snapshot(ledger);
        assertThrows(ArithmeticException.class, () -> ledger.prepareFill(fill("retry", OwnOrder.Side.BUY, 1, 1)));
        assertEquals(before, snapshot(ledger)); assertEquals(1, ledger.fills.size()); assertTrue(ledger.awaitingMarkout.isEmpty());
        assertTrue(ledger.fill(fill("retry", OwnOrder.Side.SELL, 1, 1))); // Same ID free after failed MTM arithmetic.
        var another = new StrategyLedger(); another.fill(fill("two", OwnOrder.Side.BUY, 2, 1));
        var unmarked = snapshot(another); var pending = new ArrayList<>(another.awaitingMarkout);
        assertThrows(ArithmeticException.class, () -> another.market(Long.MAX_VALUE));
        assertEquals(unmarked, snapshot(another)); assertEquals(pending, another.awaitingMarkout);
        another.market(1); assertEquals(1, snapshot(another).negativeMarkouts());
    }
}
