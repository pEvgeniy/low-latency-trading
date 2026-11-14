package org.hft.engine;

import java.io.*;
import java.math.BigDecimal;
import java.nio.file.*;
import java.util.*;
import org.hft.strategy.StrategyParameters;

/** One venue per process. Loaded before the owner EventLoop starts. */
public record ApplicationConfiguration(Venue venue, Mode mode, List<String> symbols, BigDecimal initialCash,
        Map<String,BigDecimal> quantityUnits, Map<String,StrategyParameters> strategyParameters, String matchingPolicy,
        int maxOrders, NettyConfiguration network) {
    public enum Venue { BINANCE_SPOT, COINBASE_EXCHANGE, BYBIT_SPOT }
    public enum Mode { FIXTURE_PAPER, LIVE_PAPER, LIVE_SHADOW }
    public ApplicationConfiguration {
        symbols=List.copyOf(symbols);quantityUnits=Map.copyOf(quantityUnits);strategyParameters=Map.copyOf(strategyParameters);
        if(venue==null||mode==null||symbols.isEmpty()||symbols.size()>20||new HashSet<>(symbols).size()!=symbols.size()
                ||initialCash.signum()<=0||maxOrders<10||maxOrders>100000
                ||!Set.of("FIFO","PRO_RATA").contains(matchingPolicy))throw new IllegalArgumentException("application configuration");
        if(venue==Venue.BYBIT_SPOT&&symbols.size()>10)throw new IllegalArgumentException("Bybit Spot supports at most 10 topics per subscription");
        initialCash.multiply(BigDecimal.valueOf(10000)).longValueExact();
        for(String s:symbols){
            if(!(venue==Venue.COINBASE_EXCHANGE?s.matches("[A-Z0-9]{2,12}-USD"):s.matches("[A-Z0-9]{2,12}USDT")))
                throw new IllegalArgumentException("symbol does not belong to configured venue/quote currency: "+s);
            if(quantityUnits.get(s)==null||quantityUnits.get(s).signum()<=0||!strategyParameters.containsKey(s))
                throw new IllegalArgumentException("quantity unit/quote size: "+s);
        }
        if(!symbols.equals(network.symbols()))throw new IllegalArgumentException("network symbol mismatch");
    }
    public static ApplicationConfiguration load(String[] args)throws IOException {
        var p=new Properties();
        try(var in=ApplicationConfiguration.class.getResourceAsStream("/paper-engine.properties")){if(in==null)throw new IOException("missing paper-engine.properties");p.load(in);}
        for(String arg:args)if(arg.startsWith("--config="))try(var in=Files.newInputStream(Path.of(arg.substring(9)))){p.load(in);}
        for(String arg:args){int at=arg.indexOf('=');if(!arg.startsWith("--")||at<3)throw new IllegalArgumentException("--name=value expected");
            String name=arg.substring(2,at),value=arg.substring(at+1);
            switch(name){
                case "config"->{} case "venue"->p.setProperty("market.venue",value.toUpperCase(Locale.ROOT).replace('-','_'));
                case "mode"->p.setProperty("app.mode",switch(value){case "fixture","fixture-paper"->"FIXTURE_PAPER";case "live","live-paper"->"LIVE_PAPER";case "live-shadow"->"LIVE_SHADOW";default->value;});
                case "symbols"->p.setProperty("market.symbols",value);
                case "duration-seconds"->p.setProperty("app.durationSeconds",value);
                default->throw new IllegalArgumentException("unknown option: "+name);
            }
        }
        if(!p.getProperty("paper.realOrdersEnabled","false").equals("false")||!p.getProperty("trading.realOrdersEnabled","false").equals("false")
                ||!p.getProperty("netty.eventLoopThreads","1").equals("1"))throw new IllegalArgumentException("real orders prohibited; exactly one EventLoop required");
        var venue=Venue.valueOf(p.getProperty("market.venue"));var mode=Mode.valueOf(p.getProperty("app.mode"));
        String configured=p.getProperty("paper.symbols",p.getProperty("market.symbols"));
        // Explicit CLI symbols override a file's paper.symbols alias.
        for(String a:args)if(a.startsWith("--symbols="))configured=a.substring(10);
        var symbols=Arrays.stream(configured.split(",",-1)).map(String::trim).toList();
        if(new BigDecimal(p.getProperty("paper.feeBps","0")).signum()!=0||new BigDecimal(p.getProperty("paper.slippageTicks","0")).signum()!=0)
            throw new IllegalArgumentException("this milestone explicitly supports zero fees/slippage only");
        var units=new LinkedHashMap<String,BigDecimal>();var parameters=new LinkedHashMap<String,StrategyParameters>();
        for(String s:symbols){units.put(s,new BigDecimal(p.getProperty("paper.quantityUnit."+s,"0.01")));
            parameters.put(s,new StrategyParameters(n(p,"strategy.targetInventory."+s,0),n(p,"strategy.maxPosition."+s,100),n(p,"strategy.quoteSize."+s,10),
                    n(p,"strategy.halfSpreadTicks."+s,2),n(p,"strategy.sharesPerSkewTick."+s,40),n(p,"strategy.requoteThresholdTicks."+s,2),
                    n(p,"strategy.maxMarketAgeNanos."+s,1000000000),n(p,"strategy.commandTtlNanos."+s,250000000)));
            if(new BigDecimal(p.getProperty("paper.initialPosition."+s,"0")).signum()!=0)throw new IllegalArgumentException("nonzero initial positions need priced authority; unsupported");}
        var net=new NettyConfiguration(mode==Mode.FIXTURE_PAPER?NettyConfiguration.Mode.FIXTURE_REPLAY:NettyConfiguration.Mode.LIVE_READ_ONLY,
                symbols,1000,Math.toIntExact(n(p,"market.maxFrameBytes",1048576)),Math.toIntExact(n(p,"market.maxHttpBytes",33554432)),
                Math.toIntExact(n(p,"market.maxBufferedUpdatesPerSymbol",10000)),n(p,"market.maxBufferedBytesPerSymbol",8388608),
                Math.toIntExact(n(p,"market.maxPriceLevelsPerSide",20000)),Math.toIntExact(n(p,"market.maxAttempts",4)),n(p,"market.snapshotTimeoutMillis",15000),
                n(p,"market.retryMillis",1000),n(p,"market.staleMillis",3000),n(p,"diagnostics.statusMillis",5000),n(p,"app.shutdownMillis",3000),n(p,"app.durationSeconds",0),0);
        return new ApplicationConfiguration(venue,mode,symbols,new BigDecimal(p.getProperty("paper.initialCashQuote",p.getProperty("paper.initialCashUsd","100000"))),units,parameters,
                p.getProperty("paper.matchingPolicy","FIFO"),Math.toIntExact(n(p,"paper.maxOrders",10000)),net);
    }
    public String quoteCurrency(){return venue==Venue.COINBASE_EXCHANGE?"USD":"USDT";}
    private static long n(Properties p,String key,long d){return Long.parseLong(p.getProperty(key,Long.toString(d)));}
}
