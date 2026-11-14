package org.hft.marketdata.binance;

import org.hft.marketdata.transport.PublicMarketDataClient;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Binance endpoints, stream names and REST weight policy stay inside this venue adapter. */
final class BinanceProtocol implements PublicMarketDataClient.Protocol {
    static final BinanceProtocol INSTANCE=new BinanceProtocol();
    public URI websocket(){return BinanceNetworkClient.WS;}
    public URI rest(){return BinanceNetworkClient.REST;}
    public String websocketPath(List<String> symbols){return "/stream?streams="+String.join("/",symbols.stream().map(s->s.toLowerCase(Locale.ROOT)+"@depth@100ms").toList());}
    public String metadataPath(List<String> symbols){return "/api/v3/exchangeInfo?symbols="+URLEncoder.encode("["+String.join(",",symbols.stream().map(s->"\""+s+"\"").toList())+"]",StandardCharsets.UTF_8);}
    public String snapshotPath(String symbol,int limit){return "/api/v3/depth?symbol="+symbol+"&limit="+limit;}
    public long httpSpacingMillis(int limit){return limit>1000?3000:1000;}
}
