package org.hft.experiments.risk;

import java.util.Map;
import java.util.Objects;

/**
 * All money/price units are 1/10000 currency units. One currency and whole shares per lab instance.
 */
public record RiskLimits(Budget global, Map<String, Budget> accounts, Map<String, Budget> instruments,
                         long maxMarketAgeNanos, long priceCollarUnits) {

    public record Budget(long maxOrderQty, long maxOrderNotional, long maxPosition, long maxOutstandingNotional) {
        public Budget {
            if (maxOrderQty < 0 || maxOrderNotional < 0 || maxPosition < 0 || maxOutstandingNotional < 0) {
                throw new IllegalArgumentException("negative risk limit");
            }
        }
    }

    public RiskLimits {
        Objects.requireNonNull(global);
        accounts = Map.copyOf(accounts);
        instruments = Map.copyOf(instruments);
        if (accounts.isEmpty() || instruments.isEmpty() || maxMarketAgeNanos < 0 || priceCollarUnits < 0) {
            throw new IllegalArgumentException("risk configuration");
        }
        if (accounts.keySet().stream().anyMatch(String::isBlank) || instruments.keySet().stream().anyMatch(String::isBlank)) {
            throw new IllegalArgumentException("blank scope");
        }
    }
}
