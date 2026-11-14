package org.hft.engine;

import org.hft.marketdata.InstrumentContext;
import org.hft.strategy.*;
import org.hft.simulation.CanonicalSnapshotSerializer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class NettyTradingRuntimeTest {
    @TempDir Path temp;
    @Test void defaultFixturesAreDeterministicMultiInstrumentAndIdempotentlyStop()throws Exception{
        NettyTradingRuntime.Report first;
        try(var runtime=new NettyTradingRuntime(NettyConfiguration.load(new String[0]))){runtime.start();runtime.start();first=runtime.await(Duration.ofSeconds(5));runtime.requestStop();
            assertTrue(first.fixtureAssertions());assertTrue(first.synchronizedAtLeastOnce());assertFalse(first.failed());assertEquals(3,first.books().size());
            var gap=first.checkpoints().stream().filter(c->c.label().startsWith("local gap")).findFirst().orElseThrow().status();
            assertNotEquals(InstrumentContext.State.SYNCED,gap.instruments().getFirst().state());
            assertTrue(gap.instruments().stream().skip(1).allMatch(i->i.state()==InstrumentContext.State.SYNCED));
            assertTrue(gap.instruments().getFirst().shadowBid().isEmpty());assertTrue(first.terminal().metrics().handlerCount()>0);
        }
        try(var runtime=new NettyTradingRuntime(NettyConfiguration.load(new String[0]))){runtime.start();var second=runtime.await(Duration.ofSeconds(5));assertEquals(first.books(),second.books());
            assertEquals("eea459784dbf45c7952773b75a4a12ee523f4b26340c8bc20447c911350f75c3",CanonicalSnapshotSerializer.sha256(CanonicalSnapshotSerializer.serialize(second.books())));
        }
    }
    @Test void configuredSubsetDoesNotCreateOtherContexts()throws Exception{
        try(var runtime=new NettyTradingRuntime(NettyConfiguration.load(new String[]{"--symbols=SOLUSDT"}))){runtime.start();var result=runtime.await(Duration.ofSeconds(5));assertEquals(Set.of("SOLUSDT"),result.books().keySet());assertTrue(result.fixtureAssertions());}
    }
    @Test void dangerousAndDuplicateConfigurationRejectedBeforeNetworking()throws Exception{
        assertThrows(IllegalArgumentException.class,()->NettyConfiguration.load(new String[]{"--symbols=BTCUSDT,BTCUSDT"}));
        assertThrows(IllegalArgumentException.class,()->NettyConfiguration.load(new String[]{"--venue=other"}));
        assertThrows(IllegalArgumentException.class,()->NettyConfiguration.load(new String[]{"--mode=trade"}));
        for(String setting:List.of("trading.realOrdersEnabled=true","strategy.mode=LIVE","netty.eventLoopThreads=2")){
            Path p=temp.resolve(UUID.randomUUID()+".properties");Files.writeString(p,setting);
            assertThrows(IllegalArgumentException.class,()->NettyConfiguration.load(new String[]{"--config="+p}));
        }
    }
    @Test void existingStrategyCalculationsAreUnchangedInShadowAdapter(){
        var metadata=new org.hft.marketdata.InstrumentMetadata("BTCUSDT",new java.math.BigDecimal("0.01"),new java.math.BigDecimal("0.001"));
        var shadow=new ShadowStrategyAdapter(4);var actual=shadow.evaluate(metadata,10000,10002,100,100);
        var expected=new InventoryAwareStrategy().evaluate(new MarketSnapshot("BTCUSDT",10000,10002,100,100,true),new InventorySnapshot(4,0,0,0,0),StrategyParameters.defaults());
        assertEquals(expected,actual);assertEquals(4,shadow.hypotheticalInventory());
    }
}
