package org.hft.engine;

import org.hft.paper.*;
import org.hft.simulation.CanonicalSnapshotSerializer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class TradingApplicationTest {
    @TempDir Path temp;
    private TradingApplication.Report run(String venue,String symbols,String matching)throws Exception{
        Path p=temp.resolve(venue+matching+".properties");Files.writeString(p,"paper.matchingPolicy="+matching);
        var config=ApplicationConfiguration.load(new String[]{"--venue="+venue,"--symbols="+symbols,"--config="+p});
        try(var app=new TradingApplication(config)){app.start();app.start();var report=app.await(Duration.ofSeconds(8));app.requestStop();return report;}
    }
    @Test void allVenueAdaptersAndBothMatchingPoliciesPassS1ThroughS5Deterministically()throws Exception{
        for(String venue:List.of("coinbase-exchange","binance-spot","bybit-spot"))for(String matching:List.of("FIFO","PRO_RATA")){
            String symbols=venue.equals("coinbase-exchange")?"BTC-USD,ETH-USD":"BTCUSDT,ETHUSDT";
            var a=run(venue,symbols,matching);var b=run(venue,symbols,matching);
            assertTrue(a.fixtureAssertions(),a.terminal().diagnostic());assertEquals("STOPPED",a.terminal().lifecycle());assertEquals(6,a.checkpoints().size());
            assertEquals(a,b);assertTrue(a.terminal().paper().oracleAgrees());assertTrue(a.terminal().paper().unresolved().isEmpty());
            assertEquals(0,a.terminal().paper().reserved().signum());assertEquals(2,a.terminal().paper().fills());
            assertEquals(CanonicalSnapshotSerializer.serialize(a),CanonicalSnapshotSerializer.serialize(b));
        }
    }
    @Test void oneConfiguredInstrumentCreatesOnlyOneContext()throws Exception{
        var report=run("coinbase-exchange","ETH-USD","FIFO");assertTrue(report.fixtureAssertions(),report.terminal().diagnostic());assertEquals(Set.of("ETH-USD"),report.terminal().market().keySet());
    }
    @Test void mixedVenuesRealOrdersNonzeroInventoryAndMultipleOwnersFailBeforeNetworking()throws Exception{
        for(String args:List.of("--venue=coinbase-exchange,binance-spot","--symbols=BTC-USD,BTCUSDT","--symbols=BTC-USD,BTC-USD"))
            assertThrows(IllegalArgumentException.class,()->ApplicationConfiguration.load(new String[]{args}));
        for(String property:List.of("paper.realOrdersEnabled=true","trading.realOrdersEnabled=true","netty.eventLoopThreads=2","paper.initialPosition.BTC-USD=1")){
            Path p=temp.resolve(UUID.randomUUID()+".properties");Files.writeString(p,property);assertThrows(IllegalArgumentException.class,()->ApplicationConfiguration.load(new String[]{"--config="+p}));}
    }
    @Test void defaultIsOfflinePaperAndLiveShadowMustBeExplicit()throws Exception{
        assertEquals(ApplicationConfiguration.Mode.FIXTURE_PAPER,ApplicationConfiguration.load(new String[0]).mode());
        assertEquals(ApplicationConfiguration.Mode.LIVE_SHADOW,ApplicationConfiguration.load(new String[]{"--mode=live-shadow"}).mode());
    }
}
