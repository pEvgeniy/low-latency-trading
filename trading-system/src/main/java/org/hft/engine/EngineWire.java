package org.hft.engine;

import org.hft.matching.MatchingCommand;
import org.hft.orders.OrderCommand;

sealed interface EngineWire {
    record Command(OrderCommand command) implements EngineWire { }
    record External(MatchingCommand command) implements EngineWire { }
    record Recover(long requestId) implements EngineWire { }
}
