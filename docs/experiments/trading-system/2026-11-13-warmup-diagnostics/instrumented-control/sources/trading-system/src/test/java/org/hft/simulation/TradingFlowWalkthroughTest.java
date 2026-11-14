package org.hft.simulation;

import org.hft.matching.MatchingCommand;
import org.hft.matching.MatchingOrder;
import org.hft.orders.OwnOrder;
import org.hft.risk.RiskSnapshot;
import org.hft.strategy.QuoteDecision;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Executable walkthrough: real components, logical time, no mocks or sleeps. */
class TradingFlowWalkthroughTest {
    @Test
    @DisplayName("Market data -> quotes -> risk -> exchange -> public book -> own fills -> accounting")
    void followsOneRoundTripAcrossDeliveryBoundaries() {
        var config = new SimulationConfiguration(2401, SimulationConfiguration.Policy.FIFO,
                false, 100, 1000, 20000, 1, 2);
        var s = new TradingSimulation(config);
        System.out.println("Prices: ticks; position/volume: shares; cash/PnL: half-tick * share.");

        // 1. Exchange liquidity becomes visible to the client only after ITCH delivery.
        s.seed(9990, 10010);
        until(s, 0);
        assertEquals(2, s.exchange.engine.snapshot().bids().size() + s.exchange.engine.snapshot().asks().size());
        assertTrue(s.client.book().bids().isEmpty());
        assertTrue(s.client.book().asks().isEmpty());
        assertTrue(s.client.risk.orders().isEmpty());
        trace(s, "Exchange seeded; client has not received ITCH");

        until(s, 1);
        assertEquals(9990, s.client.book().bids().getFirst().priceTicks());
        assertEquals(10010, s.client.book().asks().getFirst().priceTicks());
        assertTrue(s.client.market.view().tradingReady());
        assertTrue(s.client.risk.orders().isEmpty(), "Market delivery alone does not schedule strategy evaluation");
        trace(s, "ITCH decoded; client L3 reconstructed");

        // 2. Evaluate uses the CLIENT book. Gateway/risk reserve before wire delivery.
        s.evaluate(10);
        until(s, 10);
        assertEquals(new QuoteDecision.Quote(9998, 10), s.client.quotes.desired().bid().orElseThrow());
        assertEquals(new QuoteDecision.Quote(10002, 10), s.client.quotes.desired().ask().orElseThrow());
        String buy = s.client.quotes.workingRoots().get(OwnOrder.Side.BUY);
        String sell = s.client.quotes.workingRoots().get(OwnOrder.Side.SELL);
        assertNotNull(buy);
        assertNotNull(sell);
        assertEquals(OwnOrder.Status.PENDING_NEW, s.client.risk.order(buy).status());
        assertEquals(OwnOrder.Status.PENDING_NEW, s.client.risk.order(sell).status());
        assertTrue(s.exchange.ownOrders().isEmpty(), "SENT is not an exchange acknowledgement");
        assertAccount(s, 0, 0, 10, 10);
        trace(s, "Strategy quotes 10@9998 / 10@10002; risk reserved; commands in flight");

        // 3. Command delay = 3. Matching accepts/rests quotes, then publishes two streams.
        until(s, 13);
        assertEquals(2, s.exchange.ownOrders().size());
        assertEquals(9998, s.exchange.engine.snapshot().bids().getFirst().priceTicks());
        assertEquals(9990, s.client.book().bids().getFirst().priceTicks());
        assertEquals(OwnOrder.Status.PENDING_NEW, s.client.risk.order(buy).status());
        assertAccount(s, 0, 0, 10, 10);
        trace(s, "Matching accepted quotes; client has neither public update nor Ack yet");

        until(s, 14); // Market delay = 1; own-report delay = 2.
        assertEquals(9998, s.client.book().bids().getFirst().priceTicks());
        assertEquals(10002, s.client.book().asks().getFirst().priceTicks());
        assertEquals(OwnOrder.Status.PENDING_NEW, s.client.risk.order(buy).status());
        assertAccount(s, 0, 0, 10, 10);
        trace(s, "Public quotes arrived; own lifecycle still PENDING_NEW");

        until(s, 15);
        assertEquals(OwnOrder.Status.NEW, s.client.risk.order(buy).status());
        assertEquals(OwnOrder.Status.NEW, s.client.risk.order(sell).status());
        assertTrue(s.client.risk.order(buy).pending().isEmpty());
        assertAccount(s, 0, 0, 10, 10);
        s.snapshot(); // Independent L3/lifecycle/risk/accounting oracles at a drained boundary.
        trace(s, "Own Acks arrived; quotes NEW; no fills, cash still zero");

        // 4. External SELL crosses our bid. Matching executes at resting price 9998.
        s.external(new MatchingCommand.NewOrder("TAKE-BID", 100, "EXT",
                MatchingOrder.Side.SELL, 9998, 4), 100);
        until(s, 100);
        assertEquals(1, s.exchange.trades().size());
        assertEquals(9998, s.exchange.trades().getFirst().trade().priceTicks());
        assertEquals(4, s.exchange.trades().getFirst().trade().quantity());
        assertEquals(6, s.exchange.engine.snapshot().bids().getFirst().totalQuantity());
        assertEquals(10, s.client.book().bids().getFirst().totalQuantity());
        assertAccount(s, 0, 0, 10, 10);
        trace(s, "Exchange BUY fill 4@9998 committed; client position still zero");

        until(s, 101);
        assertEquals(6, s.client.book().bids().getFirst().totalQuantity());
        assertAccount(s, 0, 0, 10, 10);
        trace(s, "Public EXECUTE reduced L3 to 6; public data does not book own cash");

        until(s, 102);
        assertEquals(OwnOrder.Status.PARTIALLY_FILLED, s.client.risk.order(buy).status());
        assertEquals(4, s.client.risk.order(buy).cumQty());
        assertEquals(6, s.client.risk.order(buy).leavesQty());
        assertAccount(s, 4, -79984, 6, 10); // -2 * 9998 * 4
        assertEquals(16, s.client.quotes.snapshot().markToMarketPnL()); // cash + 4 * 20000
        s.snapshot();
        trace(s, "Own BUY fill applied: position +4, cash -79984, remaining bid reserve 6");

        // 5. External BUY takes 4 from our ask, closing the acquired position.
        s.external(new MatchingCommand.NewOrder("TAKE-ASK", 101, "EXT",
                MatchingOrder.Side.BUY, 10002, 4), 200);
        until(s, 201);
        assertEquals(6, s.client.book().asks().getFirst().totalQuantity());
        assertAccount(s, 4, -79984, 6, 10);
        trace(s, "Exchange SELL fill and public update done; own SELL report in flight");

        until(s, 202);
        assertEquals(OwnOrder.Status.PARTIALLY_FILLED, s.client.risk.order(sell).status());
        assertAccount(s, 0, 32, 6, 6); // 2 * (10002 - 9998) * 4
        var end = s.snapshot();
        assertEquals(2, end.reference().fillCount());
        assertEquals(0, end.reference().position());
        assertEquals(32, end.reference().cash());
        assertEquals(32, end.accounting().markToMarketPnL());
        assertEquals(end.authoritative(), end.reconstructed());
        assertFalse(s.scheduler.hasNext());
        trace(s, "Round trip settled; independent oracles PASS; two live remainders of 6");
    }

    /** Process existing events through a logical-time boundary; retain later deliveries. */
    private static void until(TradingSimulation s, long time) {
        while (s.scheduler.hasNext() && s.scheduler.snapshot().queued().getFirst().time() <= time) {
            assertEquals(1, s.drain(1)); // Break here to step through the real event loop.
        }
        s.scheduler.advanceTo(time);
    }

    private static void assertAccount(TradingSimulation s, long position, long cash, long buy, long sell) {
        var exposure = s.client.risk.snapshot().positions().get(new RiskSnapshot.PositionKey("A", "TEST"));
        assertNotNull(exposure);
        assertAll("Client accounting and risk at t=" + s.scheduler.now(),
                () -> assertEquals(position, s.client.quotes.snapshot().position(), "accounting position"),
                () -> assertEquals(cash, s.client.quotes.snapshot().cash(), "cash in half-tick * share"),
                () -> assertEquals(position, exposure.position(), "risk position"),
                () -> assertEquals(buy, exposure.outstandingBuyQty(), "unfilled BUY exposure"),
                () -> assertEquals(sell, exposure.outstandingSellQty(), "unfilled SELL exposure"));
    }

    private static void trace(TradingSimulation s, String stage) {
        var account = s.client.quotes.snapshot();
        var inventory = s.client.quotes.inventory();
        var orders = s.client.risk.orders().stream()
                .map(o -> o.side() + ":" + o.status() + " cum=" + o.cumQty() + " leaves=" + o.leavesQty()).toList();
        System.out.printf("t=%3d | %s%n      position=%d cash=%d MTM=%d reserve(B/S)=%d/%d exchangeTrades=%d queued=%d%n      %s%n",
                s.scheduler.now(), stage, account.position(), account.cash(), account.markToMarketPnL(),
                inventory.outstandingBuyQty(), inventory.outstandingSellQty(), s.exchange.trades().size(), s.scheduler.size(), orders);
    }
}
