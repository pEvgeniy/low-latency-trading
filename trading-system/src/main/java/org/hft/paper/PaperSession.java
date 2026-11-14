package org.hft.paper;

import io.netty.channel.EventLoop;
import org.hft.engine.ApplicationConfiguration;
import org.hft.gateway.*;
import org.hft.marketdata.*;
import org.hft.matching.*;
import org.hft.orders.*;
import org.hft.risk.*;
import org.hft.strategy.*;
import java.math.*;
import java.util.*;
import java.util.function.LongSupplier;

/** Single-owner local execution boundary. No network, recursive execution callbacks or public-book writes. */
public final class PaperSession {
    public enum Policy { MARKETABLE_ONLY, DETERMINISTIC_EXCHANGE }
    public record InstrumentReport(long positionLots,BigDecimal positionBase,long working,QuoteDecision desired,StrategySnapshot accounting) { }
    public record Report(BigDecimal initialCash,BigDecimal cash,BigDecimal reserved,BigDecimal availableCash,BigDecimal equity,
            BigDecimal pnl,long fills,long rejects,long cancels,long riskRejects,boolean oracleAgrees,boolean killed,
            List<String> unresolved,Map<String,InstrumentReport> instruments,List<PaperOrderState> orders) {
        public Report { unresolved=List.copyOf(unresolved);instruments=Map.copyOf(instruments);orders=List.copyOf(orders); }
    }
    private final EventLoop owner;
    private final ApplicationConfiguration config;
    private final LongSupplier clock;
    private final Policy policy;
    private final int eventCapacity;
    private final PreTradeRiskManager risk;
    private final GatewayControl gateway;
    private final Map<String,QuoteManager> managers=new LinkedHashMap<>();
    private final Map<String,MarketDataAdapter.View> markets=new LinkedHashMap<>();
    private final Map<String,MarketDataAdapter.View> lastUsable=new HashMap<>();
    private final Map<String,PaperOrderState> states=new LinkedHashMap<>();
    private final Map<String,OrderUpdate> appliedFills=new LinkedHashMap<>();
    private final Map<String,MatchingEngine> matching=new LinkedHashMap<>();
    private final Map<Long,String> matchingRoots=new HashMap<>();
    private final Map<String,Long> matchingIds=new HashMap<>();
    private final ArrayDeque<OrderCommand> commands=new ArrayDeque<>();
    private final ArrayDeque<OrderUpdate> events=new ArrayDeque<>();
    // Conservative lifetime high-water consumption per price: an unchanged/replenished public level cannot recreate spent volume.
    private final Map<String,Long> consumed=new HashMap<>();
    private final Set<String> suspended=new HashSet<>(),seenReady=new HashSet<>();
    private long sequence,nextMatching,fillCount,rejects,cancels,riskRejects;
    private boolean unknownNext,holdUnknown,autoQuotes=true,halted,closed,failed;
    private BigDecimal cash;
    public PaperSession(EventLoop owner,ApplicationConfiguration config,LongSupplier clock,Policy policy){this(owner,config,clock,policy,4096);}
    PaperSession(EventLoop owner,ApplicationConfiguration config,LongSupplier clock,Policy policy,int eventCapacity){
        if(eventCapacity<2||eventCapacity>4096)throw new IllegalArgumentException("paper event capacity");this.eventCapacity=eventCapacity;
        this.owner=owner;this.config=config;this.clock=clock;this.policy=policy;cash=config.initialCash();
        long budget=config.initialCash().multiply(BigDecimal.valueOf(PreTradeRiskManager.MONEY_SCALE)).longValueExact();
        var b=new RiskLimits.Budget(10000,budget,10000,budget);var instruments=new LinkedHashMap<String,RiskLimits.Budget>();config.symbols().forEach(s->instruments.put(s,b));
        risk=new PreTradeRiskManager(new RiskLimits(b,Map.of("SIMULATED",b),instruments,1_000_000_000L,Long.MAX_VALUE/4),this::send,clock);
        risk.tradingReady(true);
        gateway=new GatewayControl(risk,clock,256,1000,1000);
        if(policy==Policy.DETERMINISTIC_EXCHANGE)for(String s:config.symbols())matching.put(s,new MatchingEngine(s,config.matchingPolicy().equals("FIFO")?new FifoAllocationPolicy():new ProRataAllocationPolicy()));
    }
    private void check(){if(!owner.inEventLoop())throw new IllegalStateException("paper mutation outside trading owner");}
    private BigDecimal tickValue(String s){return markets.get(s).metadata().tickSize().multiply(config.quantityUnits().get(s));}
    private long ticks(String s,BigDecimal value){return value.divide(tickValue(s)).longValueExact();}
    public void automaticQuotes(boolean enabled){check();autoQuotes=enabled;}
    public void observe(Map<String,MarketDataAdapter.View> views){check();if(closed)return;
        for(var e:views.entrySet()){
            var previous=lastUsable.get(e.getKey());
            if(managers.containsKey(e.getKey())&&previous!=null&&!previous.metadata().equals(e.getValue().metadata())){
                kill();throw new IllegalStateException("instrument scale changed; restart paper session with explicit account authority: "+e.getKey());
            }
        }
        markets.putAll(views);
        for(var e:views.entrySet()){
            String s=e.getKey();var v=e.getValue();
            boolean validLevels=!v.levels().bids().isEmpty()&&!v.levels().asks().isEmpty()&&v.levels().bids().getFirst().priceTicks()<v.levels().asks().getFirst().priceTicks();
            if(validLevels)lastUsable.put(s,v);
            else {
                if(seenReady.contains(s))suspended.add(s);
                invalidateInstrument(s);var prior=lastUsable.get(s);
                if(prior!=null)risk.marketData(s,new PreTradeRiskManager.MarketData(money(tickValue(s).multiply(BigDecimal.valueOf(prior.levels().bids().getFirst().priceTicks()))),
                        money(tickValue(s).multiply(BigDecimal.valueOf(prior.levels().asks().getFirst().priceTicks()))),prior.receivedNanos(),false));
                continue;
            }
            long bid=v.levels().bids().getFirst().priceTicks(),ask=v.levels().asks().getFirst().priceTicks();
            if(!managers.containsKey(s)){
                BigDecimal unit=config.quantityUnits().get(s);unit.divide(v.metadata().quantityStep(),0,RoundingMode.UNNECESSARY).longValueExact();
                var parameters=config.strategyParameters().get(s);
                managers.put(s,new QuoteManager("SIMULATED",s,risk,gateway,clock,parameters,tickValue(s)));
            }
            if(v.ready())seenReady.add(s);else if(seenReady.contains(s))suspended.add(s);
            boolean ready=v.ready()&&!halted&&!suspended.contains(s);
            risk.marketData(s,new PreTradeRiskManager.MarketData(money(tickValue(s).multiply(BigDecimal.valueOf(bid))),money(tickValue(s).multiply(BigDecimal.valueOf(ask))),v.receivedNanos(),ready));
            if(!v.ready()&&states.values().stream().anyMatch(o->o.instrument().equals(s)&&!terminal(o.status())))invalidateInstrument(s);
            managers.get(s).onMarket(new MarketSnapshot(s,bid,ask,v.receivedNanos(),Math.max(clock.getAsLong(),v.receivedNanos()),ready),null,autoQuotes);
        }
        gateway.drain();
    }
    public GatewayDecision submit(String id,String symbol,OwnOrder.Side side,long quantity,long priceTicks){check();
        if(closed||states.size()+commands.size()>=config.maxOrders())throw new IllegalStateException("bounded paper order history exhausted");
        var d=gateway.submit(new GatewayCommand("SIMULATED",new OrderCommand.New(id,symbol,side,quantity,tickValue(symbol).multiply(BigDecimal.valueOf(priceTicks))),Math.addExact(clock.getAsLong(),1_000_000_000L)));
        if(d.reason()==GatewayDecision.Reason.RISK_REJECTED)riskRejects++;return d;}
    public GatewayDecision cancel(String id,String root){check();cancels++;return gateway.submit(new GatewayCommand("SIMULATED",new OrderCommand.Cancel(id,root),Math.addExact(clock.getAsLong(),1_000_000_000L)));}
    private OrderGateway.Outcome send(RiskReservation token){check();
        if(commands.size()>=256||(!(token.command() instanceof OrderCommand.Cancel)&&states.size()+commands.size()>=config.maxOrders()))return OrderGateway.Outcome.DEFINITELY_NOT_SENT;
        commands.addLast(token.command());
        if(unknownNext){unknownNext=false;holdUnknown=true;return OrderGateway.Outcome.UNKNOWN;}return OrderGateway.Outcome.SENT;}
    public void unknownNextSend(){check();unknownNext=true;}
    /** At most 64 commands and 64 execution events per owner turn. Caller schedules the next turn. */
    public boolean pump(){check();if(failed)return false;int n=0;while(!commands.isEmpty()&&n++<64)execute(commands.removeFirst());
        if(!holdUnknown){n=0;while(!events.isEmpty()&&n++<64)deliver(events.removeFirst());}
        gateway.drain();return !commands.isEmpty()||(!holdUnknown&&!events.isEmpty());}
    private void enqueue(OrderUpdate e){if(events.size()>=eventCapacity){failed=true;halted=true;gateway.activateKillSwitch(KillReason.PROTOCOL);throw new IllegalStateException("critical paper event overflow; halted with obligations retained");}events.addLast(e);}
    private OrderUpdate event(PaperOrderState o,OrderUpdate.Kind kind,String request,String orig,long quantity,BigDecimal price){return new OrderUpdate("SIM-E"+(++sequence),kind,request,orig,o.exchangeOrderId(),o.instrument(),o.side(),quantity,price,false);}
    private static boolean terminal(OwnOrder.Status s){return s==OwnOrder.Status.FILLED||s==OwnOrder.Status.CANCELED||s==OwnOrder.Status.REJECTED;}
    private void execute(OrderCommand c){
        if(c instanceof OrderCommand.New n){
            var o=new PaperOrderState(n.requestId(),n.symbol(),n.side(),n.price(),n.quantity(),n.quantity(),0,OwnOrder.Status.NEW,"SIM-O"+(++sequence),sequence,sequence,0,policy.name());
            states.put(n.requestId(),o);
            // Final shared cash guard sees all reserved commands, including the currently dispatching batch.
            BigDecimal reserved=reserved();
            if(reserved.compareTo(cash.max(BigDecimal.ZERO))>0){states.put(n.requestId(),copy(o,0,0,OwnOrder.Status.REJECTED,0));rejects++;
                enqueue(event(o,OrderUpdate.Kind.REJECTED,n.requestId(),"",0,BigDecimal.ZERO));return;}
            enqueue(event(o,OrderUpdate.Kind.ACCEPTED,n.requestId(),"",n.quantity(),n.price()));
            if(holdUnknown)return; // Unknown dispatch freezes execution until explicit local authority.
            if(policy==Policy.MARKETABLE_ONLY)marketable(o);else{
                long id=++nextMatching;matchingRoots.put(id,n.requestId());matchingIds.put(n.requestId(),id);
                match(n.symbol(),new MatchingCommand.NewOrder(n.requestId(),id,"SIMULATED",MatchingOrder.Side.valueOf(n.side().name()),ticks(n.symbol(),n.price()),n.quantity()));}
        }else if(c instanceof OrderCommand.Cancel cancel){
            var o=states.get(cancel.rootId());if(o==null)throw new IllegalStateException("unknown local cancel authority");
            if(terminal(o.status())){enqueue(event(o,OrderUpdate.Kind.CANCEL_REJECTED,cancel.requestId(),o.clientOrderId(),0,BigDecimal.ZERO));return;}
            enqueue(event(o,OrderUpdate.Kind.CANCEL_PENDING,cancel.requestId(),o.clientOrderId(),0,BigDecimal.ZERO));
            if(policy==Policy.DETERMINISTIC_EXCHANGE&&matchingIds.containsKey(o.clientOrderId()))match(o.instrument(),new MatchingCommand.CancelOrder(cancel.requestId(),matchingIds.get(o.clientOrderId()),"SIMULATED"));
            states.put(o.clientOrderId(),copy(o,0,o.cumulativeQuantity(),OwnOrder.Status.CANCELED,++sequence));
            enqueue(event(o,OrderUpdate.Kind.REDUCED,o.clientOrderId(),"",o.remainingQuantity(),BigDecimal.ZERO));
        }else throw new IllegalArgumentException("paper replaces use QuoteManager Cancel -> Ack -> New");
    }
    private static PaperOrderState copy(PaperOrderState o,long leaves,long cum,OwnOrder.Status status,long cancel){return new PaperOrderState(o.clientOrderId(),o.instrument(),o.side(),o.limitPrice(),o.originalQuantity(),leaves,cum,status,o.exchangeOrderId(),o.creationSequence(),o.ackSequence(),cancel,o.policy());}
    private void marketable(PaperOrderState o){var v=markets.get(o.instrument());if(v==null||!v.ready()||halted||clock.getAsLong()-v.receivedNanos()>1_000_000_000L)return;
        var levels=o.side()==OwnOrder.Side.BUY?v.levels().asks():v.levels().bids();
        for(var level:levels){long limit=ticks(o.instrument(),o.limitPrice());if(o.side()==OwnOrder.Side.BUY?level.priceTicks()>limit:level.priceTicks()<limit)break;
            String key=o.instrument()+":"+o.side()+":"+level.priceTicks();
            long displayed=new BigDecimal(v.metadata().quantityText(level.quantity())).divide(config.quantityUnits().get(o.instrument()),0,RoundingMode.DOWN).longValueExact();
            long used=consumed.getOrDefault(key,0L),available=Math.max(0,displayed-used);long qty=Math.min(states.get(o.clientOrderId()).remainingQuantity(),available);
            if(qty>0){if(consumed.size()>=config.maxOrders()&&!consumed.containsKey(key)){kill();return;}consumed.put(key,Math.addExact(used,qty));fill(o.clientOrderId(),qty,level.priceTicks());}
            if(states.get(o.clientOrderId()).remainingQuantity()==0)break;
        }
    }
    private void fill(String root,long qty,long priceTicks){var o=states.get(root);long cum=Math.addExact(o.cumulativeQuantity(),qty),leaves=Math.subtractExact(o.remainingQuantity(),qty);
        states.put(root,copy(o,leaves,cum,leaves==0?OwnOrder.Status.FILLED:OwnOrder.Status.PARTIALLY_FILLED,o.cancelSequence()));
        enqueue(event(o,OrderUpdate.Kind.FILL,o.clientOrderId(),"",qty,tickValue(o.instrument()).multiply(BigDecimal.valueOf(priceTicks))));}
    private void match(String symbol,MatchingCommand command){var engine=matching.get(symbol);var result=engine.apply(command);
        for(var trade:result.trades()){String resting=matchingRoots.get(trade.restingOrderId()),aggressor=matchingRoots.get(trade.aggressorOrderId());
            if(resting!=null)fill(resting,trade.quantity(),trade.priceTicks());if(aggressor!=null)fill(aggressor,trade.quantity(),trade.priceTicks());}
        if(!engine.publishNext(batch->{}))throw new IllegalStateException("matching outbox missing");}
    public void external(String symbol,OwnOrder.Side side,long qty,long price){check();if(policy!=Policy.DETERMINISTIC_EXCHANGE)throw new IllegalStateException("fixture policy only");
        long id=++nextMatching;match(symbol,new MatchingCommand.NewOrder("EXT"+id,id,"EXTERNAL",MatchingOrder.Side.valueOf(side.name()),price,qty));}
    private void deliver(OrderUpdate e){var manager=managers.get(e.symbol());boolean accepted=manager==null?gateway.onEvent(e):manager.onExecution(e);
        if(accepted&&e.kind()==OrderUpdate.Kind.FILL){appliedFills.put(e.eventId(),e);BigDecimal value=e.price().multiply(BigDecimal.valueOf(e.quantity()));cash=e.side()==OwnOrder.Side.BUY?cash.subtract(value):cash.add(value);fillCount++;}}
    public void duplicateLastFill(){check();if(!appliedFills.isEmpty())deliver(appliedFills.values().stream().reduce((a,b)->b).orElseThrow());}
    public void kill(){check();halted=true;gateway.activateKillSwitch(KillReason.OPERATOR);}
    private void invalidateInstrument(String symbol){
        // Local transport remains connected: request explicit simulated cancels, never invent acknowledgements.
        for(var o:risk.orders())if(o.symbol().equals(symbol)&&!o.terminal()&&o.pending().isEmpty())cancel("MD-C"+(++sequence),o.rootId());
    }
    /** Authority comes from separate simulator state; UNKNOWN reservations persist until this boundary. */
    public boolean reconcile(boolean authorize){check();
        if(failed)return false; // An incomplete critical event history needs an external full priced recovery.
        if(!commands.isEmpty())return false; // Simulator must first reach an ordered command boundary.
        // Deliver every known execution BEFORE order authority, so priced accounting is never inferred from CumQty.
        if(risk.reconciliationRequired()){
            if(events.stream().anyMatch(e->e.kind()==OrderUpdate.Kind.FILL))return false; // Never discard a priced unknown fill.
            events.clear(); // Acceptance/cancel state is authoritatively confirmed below.
        }else if(!events.isEmpty())return false; // Drain in bounded pump() turns before requesting authority.
        holdUnknown=false;gateway.onTransportReconnected();long epoch=gateway.beginReconciliation();var authority=new ArrayList<ExecutionJournal.Reconciliation>();
        for(var o:states.values())authority.add(new ExecutionJournal.Reconciliation(o.clientOrderId(),o.clientOrderId(),o.exchangeOrderId(),o.status(),o.originalQuantity(),o.cumulativeQuantity(),o.remainingQuantity(),o.limitPrice()));
        boolean ok=gateway.onReconciliationCompleted(new ReconciliationResult(epoch,true,authority));
        risk.tradingReady(markets.size()==config.symbols().size()&&markets.values().stream().allMatch(MarketDataAdapter.View::ready));
        if(ok&&authorize&&gateway.reset(new GatewayControl.ResetAuthorization("configured-paper-operator",true))){halted=false;suspended.clear();observe(Map.copyOf(markets));return true;}return false;
    }
    public void shutdown(){check();closed=true;autoQuotes=false;kill();}
    public boolean tradingReady(){check();return !closed&&!halted&&!risk.killSwitch()&&suspended.isEmpty()&&!risk.reconciliationRequired();}
    private BigDecimal reserved(){return BigDecimal.valueOf(risk.snapshot().global().outstandingNotional(),4);}
    private static long money(BigDecimal amount){return amount.multiply(BigDecimal.valueOf(10000)).longValueExact();}
    public Report report(){check();BigDecimal reference=config.initialCash(),equity=cash;var positions=new HashMap<String,Long>();
        for(var e:appliedFills.values()){long signed=e.side()==OwnOrder.Side.BUY?e.quantity():-e.quantity();positions.merge(e.symbol(),signed,Math::addExact);reference=reference.subtract(e.price().multiply(BigDecimal.valueOf(signed)));}
        var out=new LinkedHashMap<String,InstrumentReport>();boolean agrees=reference.compareTo(cash)==0;
        for(var entry:managers.entrySet()){String symbol=entry.getKey();var m=entry.getValue();long p=m.inventory().position();agrees&=positions.getOrDefault(symbol,0L)==p;
            // Existing StrategyLedger uses half ticks; convert only at this account boundary.
            var snap=m.snapshot();BigDecimal ledgerCash=tickValue(symbol).multiply(BigDecimal.valueOf(snap.cash())).divide(BigDecimal.valueOf(2));
            BigDecimal symbolCash=BigDecimal.ZERO;for(var f:appliedFills.values())if(f.symbol().equals(symbol))symbolCash=symbolCash.add(f.price().multiply(BigDecimal.valueOf(f.side()==OwnOrder.Side.BUY?-f.quantity():f.quantity())));
            agrees&=ledgerCash.compareTo(symbolCash)==0;
            var market=markets.get(symbol);if(!market.levels().bids().isEmpty()&&!market.levels().asks().isEmpty())equity=equity.add(tickValue(symbol).multiply(BigDecimal.valueOf(market.levels().bids().getFirst().priceTicks()).add(BigDecimal.valueOf(market.levels().asks().getFirst().priceTicks()))).multiply(BigDecimal.valueOf(p)).divide(BigDecimal.valueOf(2)));
            long working=risk.orders().stream().filter(o->o.symbol().equals(symbol)&&!o.terminal()).count();
            var desired=tradingReady()&&market.ready()?m.desired():new QuoteDecision(Optional.empty(),Optional.empty(),QuoteDecision.Reason.NOT_READY);
            out.put(symbol,new InstrumentReport(p,config.quantityUnits().get(symbol).multiply(BigDecimal.valueOf(p)),working,desired,snap));}
        var unresolved=risk.orders().stream().filter(o->o.reconciliationRequired()||o.pending().isPresent()||!o.terminal()).map(OwnOrder::rootId).toList();
        return new Report(config.initialCash(),cash,reserved(),cash.subtract(reserved()),equity,equity.subtract(config.initialCash()),fillCount,rejects,cancels,riskRejects,agrees,risk.killSwitch(),unresolved,out,new ArrayList<>(states.values()));}
    public record Audit(List<ExecutionJournal.Entry> journal,List<OwnOrder> orders){public Audit{journal=List.copyOf(journal);orders=List.copyOf(orders);}}
    public Audit audit(){check();return new Audit(risk.journal(),risk.orders());}
}

