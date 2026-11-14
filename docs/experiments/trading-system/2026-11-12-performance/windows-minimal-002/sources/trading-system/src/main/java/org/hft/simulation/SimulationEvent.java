package org.hft.simulation;

import org.hft.orders.OrderCommand;
import org.hft.orders.OrderUpdate;
import org.hft.marketdata.itch.ItchSessionReceiver;
import org.hft.matching.MatchingCommand;

/** Immutable delivery boundaries; every downstream exchange/client transition returns to the loop. */
sealed interface SimulationEvent {
    record External(MatchingCommand command) implements SimulationEvent { }
    record Dispatch(OrderCommand command) implements SimulationEvent { }
    record Market(SyntheticItch.Packet packet, ItchSessionReceiver.Feed feed) implements SimulationEvent { }
    record Own(long sequence, OrderUpdate update) implements SimulationEvent { }
    record Evaluate() implements SimulationEvent { }
    record Step(int index, int choice) implements SimulationEvent { }
    record Bootstrap(String session, int locate, org.hft.orderbook.BookSnapshot snapshot) implements SimulationEvent { }
    record Control(Kind kind) implements SimulationEvent { }
    enum Kind { HEARTBEAT, RECOVER_MARKET, DISCONNECT, RECONNECT, KILL, RECONCILE_BAD, RECONCILE_GOOD, RESET, ROLLOVER, SWITCH_SESSION, CHECKPOINT }
}
