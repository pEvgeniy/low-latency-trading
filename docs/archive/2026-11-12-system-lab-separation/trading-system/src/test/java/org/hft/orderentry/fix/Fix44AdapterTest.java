package org.hft.orderentry.fix;

import org.hft.orders.*;
import org.hft.examples.fix.FixLifecycleExample;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.hft.orders.OrderReport.*;
import static org.hft.orders.OwnOrder.*;
import static org.junit.jupiter.api.Assertions.*;

class Fix44AdapterTest {
    private final Fix44Adapter adapter = new Fix44Adapter();
    private static final String NEW = "35=8|37=X1|11=N1|17=E1|150=0|39=0|55=TEST|54=1|38=100|14=0|151=100|44=250.50|";
    private static final String TRADE = "35=8|37=X1|11=N1|17=T1|150=F|39=1|55=TEST|54=1|38=100|14=40|151=60|44=250.50|32=40|31=250.50|";

    @Test void independentLiteralTagsFix44TradeCodeAndDecimalPrices() {
        var parsed = (ExecutionReport) adapter.parseReport(TRADE);
        assertEquals("T1", parsed.execId());
        assertEquals("X1", parsed.orderId());
        assertEquals("N1", parsed.clOrdId());
        assertEquals(ExecType.TRADE, parsed.execType());
        assertEquals(OrdStatus.PARTIALLY_FILLED, parsed.ordStatus());
        assertEquals(100, parsed.orderQty());
        assertEquals(40, parsed.cumQty());
        assertEquals(60, parsed.leavesQty());
        assertEquals(40, parsed.lastQty());
        assertEquals(new BigDecimal("250.5"), parsed.lastPx());
        assertEquals(parsed, adapter.parseReport(TRADE.replace('|', '\u0001')));
        assertEquals(parsed, adapter.parseReport(adapter.reportBody(parsed)));
        assertEquals(parsed, adapter.parseReport(TRADE.replace("250.50", "250.5000") + "43=Y|"));
        // FIX 4.4 uses ExecType=F for either partial or complete trade, status 1 or 2 separately.
        assertThrows(IllegalArgumentException.class, () -> adapter.parseReport(TRADE.replace("150=F|", "150=1|")));
    }

    @Test void independentLiteralsCoverEverySupportedExecutionType() {
        List<String> bodies = List.of(NEW,
                "35=8|37=X1|11=C1|41=N1|17=E2|150=6|39=6|55=TEST|54=1|38=100|14=40|151=60|44=250.50|",
                "35=8|37=X1|11=C1|41=N1|17=E3|150=4|39=4|55=TEST|54=1|38=100|14=60|151=0|44=250.50|",
                "35=8|37=X1|11=R1|41=N1|17=E4|150=E|39=E|55=TEST|54=1|38=100|14=40|151=60|44=250.50|",
                "35=8|37=X1|11=R1|41=N1|17=E5|150=5|39=1|55=TEST|54=1|38=150|14=60|151=90|44=251|",
                "35=8|37=NONE|11=N2|17=E6|150=8|39=8|55=TEST|54=2|38=100|14=0|151=0|44=250.50|");
        List<ExecType> types = List.of(ExecType.NEW, ExecType.PENDING_CANCEL, ExecType.CANCELED,
                ExecType.PENDING_REPLACE, ExecType.REPLACED, ExecType.REJECTED);
        for (int i = 0; i < bodies.size(); i++) {
            var message = (ExecutionReport) adapter.parseReport(bodies.get(i));
            assertEquals(types.get(i), message.execType());
            assertEquals(0, message.lastQty());
            assertEquals(message, adapter.parseReport(adapter.reportBody(message)));
        }
    }

    @Test void cancelRejectUsesClOrdIdOrigClOrdIdAndResponseToWithoutExecId() {
        var cancel = (CancelReject) adapter.parseReport("35=9|37=X1|11=C1|41=N1|39=1|434=1|102=0|");
        assertEquals(Action.CANCEL, cancel.responseTo());
        assertEquals("C1", cancel.clOrdId());
        assertEquals("N1", cancel.origClOrdId());
        assertEquals(OrdStatus.PARTIALLY_FILLED, cancel.ordStatus());
        assertEquals(cancel, adapter.parseReport(adapter.reportBody(cancel)));
        var replace = (CancelReject) adapter.parseReport("35=9|37=X1|11=R1|41=N1|39=0|434=2|102=99|");
        assertEquals(Action.REPLACE, replace.responseTo());
        assertFalse(adapter.reportBody(replace).contains("17="));
    }

    @Test void literalCommandBodiesPreserveTotalReplacementQuantityAndAcceptedVersion() {
        var n = adapter.parseRequest("35=D|11=N1|55=TEST|54=1|38=100|40=2|44=250.50|");
        assertEquals(Action.NEW, n.action());
        assertEquals(new BigDecimal("250.5"), n.price());
        var c = adapter.parseRequest("35=F|11=C1|41=R1|55=TEST|54=1|38=100|");
        assertEquals(Action.CANCEL, c.action());
        assertEquals("R1", c.origClOrdId());
        var r = adapter.parseRequest("35=G|11=R2|41=R1|55=TEST|54=1|38=150|40=2|44=251|");
        assertEquals(Action.REPLACE, r.action());
        assertEquals(150, r.orderQty());
        assertEquals("R1", r.origClOrdId());
    }

    @Test void malformedAndUnsupportedFixtureBodiesFailClosed() {
        for (String bad : List.of("", "35=8", NEW + "14=0|", NEW + "garbage|", NEW + "9=100|",
                NEW + "999=unknown|", NEW.replace("35=8|", "35=3|"), NEW.replace("54=1|", "54=3|"),
                NEW.replace("17=E1|", ""), NEW.replace("38=100|", "38=100.0|"),
                NEW.replace("38=100|", "38=9223372036854775808|"), NEW.replace("151=100|", "151=-1|"),
                NEW.replace("14=0|", "14=101|"), NEW.replace("44=250.50|", "44=2.505E2|"),
                NEW.replace("44=250.50|", "44=0|"), NEW + "43=?|", NEW.replaceFirst("\\|", "\u0001"),
                TRADE.replace("31=250.50|", ""), TRADE.replace("32=40|", "32=0|"),
                NEW + "32=1|31=250|", "35=9|37=X1|11=C1|41=N1|39=0|434=3|102=0|")) {
            assertThrows(IllegalArgumentException.class, () -> adapter.parseReport(bad), bad);
        }
    }

    @Test void malformedCommandsAreRejectedAndDoublePricesNeverEnterModel() {
        for (String bad : List.of("35=D|11=N1|55=TEST|54=1|38=0|40=2|44=250.50|",
                "35=D|11=N1|55=TEST|54=1|38=1|40=1|44=250.50|",
                "35=D|11=N1|41=OLD|55=TEST|54=1|38=1|40=2|44=250.50|",
                "35=G|11=R1|55=TEST|54=1|38=150|40=2|44=251|",
                "35=F|11=C1|41=N1|55=TEST|54=1|38=100|44=251|")) {
            assertThrows(IllegalArgumentException.class, () -> adapter.parseRequest(bad));
        }
        var request = new OrderCommand.New("N1", "TEST", Side.BUY, 1, new BigDecimal("0.100000000000000001"));
        var strategy = new FixLifecycleExample();
        var parsed = adapter.parseRequest(strategy.submit(request));
        assertEquals(request.price(), parsed.price());
    }

    @Test void literalCoreScenarioIndependentlyChecksMockAndTrackerAgreement() {
        var strategy = new FixLifecycleExample();
        strategy.submit(new OrderCommand.New("N1", "TEST", Side.BUY, 100, new BigDecimal("250.50")));
        strategy.receive(NEW);
        strategy.receive(TRADE);
        strategy.submit(new OrderCommand.Cancel("C1", "N1"));
        strategy.receive("35=8|37=X1|11=C1|41=N1|17=P1|150=6|39=6|55=TEST|54=1|38=100|14=40|151=60|44=250.50|");
        String fill20 = "35=8|37=X1|11=N1|17=T2|150=F|39=6|55=TEST|54=1|38=100|14=60|151=40|44=250.50|32=20|31=250.50|";
        strategy.receive(fill20);
        strategy.receive("35=8|37=X1|11=C1|41=N1|17=CANCELED|150=4|39=4|55=TEST|54=1|38=100|14=60|151=0|44=250.50|");
        assertFalse(strategy.receive(fill20));
        var order = strategy.tracker().order("N1");
        assertEquals(Status.CANCELED, order.status());
        assertEquals(60, order.cumQty());
        assertEquals(0, order.leavesQty());
        assertEquals(40, order.canceledRemainder());
    }
}
