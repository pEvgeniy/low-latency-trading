package org.hft.gateway;

import org.hft.orders.OrderCommand;
import java.util.Objects;

/** account is required for New; Replace/Cancel use the existing order's risk binding. Deadline is exclusive. */
public record GatewayCommand(String account, OrderCommand command, long deadlineNanos) {
    public GatewayCommand {
        Objects.requireNonNull(account); Objects.requireNonNull(command);
        if (deadlineNanos < 0 || command instanceof OrderCommand.New && account.isBlank()) throw new IllegalArgumentException("command metadata");
    }
}
