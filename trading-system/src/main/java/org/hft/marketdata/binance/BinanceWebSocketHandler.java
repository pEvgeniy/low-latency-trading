package org.hft.marketdata.binance;

import org.hft.marketdata.transport.PublicWebSocketHandler;
import java.util.function.Consumer;

/** Existing transport-test/API facade; protocol-neutral implementation is shared with Coinbase. */
public final class BinanceWebSocketHandler extends PublicWebSocketHandler {
    public BinanceWebSocketHandler(int maximum,Runnable up,Runnable down,Consumer<byte[]> frames,Consumer<Throwable> failure){super(maximum,up,down,frames,failure);}
}
