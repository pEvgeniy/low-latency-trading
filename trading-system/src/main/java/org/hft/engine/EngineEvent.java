package org.hft.engine;

import org.hft.simulation.SimulatedExchange;
import org.hft.simulation.SyntheticItch;

import org.hft.matching.MatchingCommand;
import org.hft.orders.ExecutionJournal;
import org.hft.orders.OrderUpdate;
import java.util.List;

/** Detached normalized boundaries. No callbacks, buffers or mutable domain references. */
sealed interface EngineEvent {
    enum Action { START, RESTART, EVALUATE, RECOVER, AUTHORIZE, KILL, GAP, EXECUTION_LOSS, STOP, TICK, FINISH, FAILURE }
    record Control(Action action, String operator, boolean authorized) implements EngineEvent {
        Control(Action action) { this(action, "", false); }
    }
    record Market(SyntheticItch.Packet packet) implements EngineEvent { }
    record Own(long sequence, OrderUpdate update) implements EngineEvent { }
    record External(MatchingCommand command) implements EngineEvent {
        public External {
            java.util.Objects.requireNonNull(command);
            if (command.participant().equals("MM")) throw new IllegalArgumentException("own orders require risk/gateway dispatch");
        }
    }
    record Recovery(long requestId, List<SyntheticItch.Packet> market, List<SimulatedExchange.OwnDelivery> own,
                    List<ExecutionJournal.Reconciliation> authority, long nextOwn) implements EngineEvent {
        public Recovery { market = List.copyOf(market); own = List.copyOf(own); authority = List.copyOf(authority); }
    }
}
