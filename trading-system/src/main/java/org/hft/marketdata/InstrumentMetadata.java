package org.hft.marketdata;

import java.math.BigDecimal;

/** Exact instrument units: one price tick and one quantity step, never binary floating point. */
public record InstrumentMetadata(String symbol, BigDecimal tickSize, BigDecimal quantityStep) {
    public InstrumentMetadata {
        if (symbol == null || !symbol.matches("[A-Z0-9][A-Z0-9-]{1,19}") || tickSize == null || quantityStep == null
                || tickSize.signum() <= 0 || quantityStep.signum() <= 0 || Math.abs((long)tickSize.scale())>18
                || Math.abs((long)quantityStep.scale())>18 || tickSize.precision()>32 || quantityStep.precision()>32) throw new IllegalArgumentException("metadata");
    }
    public long price(String decimal) { return units(decimal,tickSize,false); }
    public long quantity(String decimal) { return units(decimal,quantityStep,true); }
    private static long units(String text,BigDecimal step,boolean zero) {
        if (text == null || text.length() > 48 || !text.matches("[0-9]+(?:\\.[0-9]+)?")) throw new IllegalArgumentException("plain nonnegative decimal required");
        long value = new BigDecimal(text).divide(step,0,java.math.RoundingMode.UNNECESSARY).longValueExact();
        if (value < 0 || (!zero && value == 0)) throw new IllegalArgumentException("invalid decimal units");
        return value;
    }
    public String priceText(long ticks) { return tickSize.multiply(BigDecimal.valueOf(ticks)).stripTrailingZeros().toPlainString(); }
    public String quantityText(long units) { return quantityStep.multiply(BigDecimal.valueOf(units)).stripTrailingZeros().toPlainString(); }
    public String midText(long bid,long ask) {
        return tickSize.multiply(BigDecimal.valueOf(Math.addExact(bid,ask))).divide(BigDecimal.valueOf(2)).stripTrailingZeros().toPlainString();
    }
}
