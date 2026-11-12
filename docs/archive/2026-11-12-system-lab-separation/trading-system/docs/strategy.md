# LLT-023.3 — Inventory-Aware Market Making Strategy

Deterministic correctness lab, созданная Codex по прямому запросу. Не считать
самостоятельной работой учащегося. Quote calculation, quote lifecycle и strategy accounting
отделены от прежних matching engine, OwnOrder tracker/journal, atomic Risk Manager и
GatewayControl. Их бизнес-правила и исходники не менялись.

```powershell
.\gradlew.bat :trading-system:testStrategy
```

## Quote calculation и единицы

`MarketMakingStrategy.evaluate(MarketSnapshot, InventorySnapshot, StrategyParameters)`
реализована чистым `InventoryAwareStrategy`, без чтения часов или изменения заявок.
Defaults: target0, maxPosition100 shares, quoteSize10 shares, halfSpread2 ticks,
skew1 tick/40 shares, requoteThreshold2 ticks; maxMarketAge1s, commandTTL250ms.
MarketSnapshot включает received/observed monotonic timestamps и tradingReady.
Locked/crossed/неположительный observed market отклоняется. Stale/not-ready не даёт quotes.

Mid хранится точно в half-ticks: `midHalf = bestBid + bestAsk`. Checked integer calculation:
skew=floorDiv(position−target,40), reservationHalf=midHalf−2×skew,
bid=floor((reservationHalf−4)/2), ask=ceil((reservationHalf+4)/2).
Отрицательная дробь skew округляется к минус бесконечности: inventory−1 даёт skew−1.
Это заданная учебная асимметрия. Для нечётного mid bid округляется вниз, ask вверх.
Bid ограничивается сверху bestAsk−1, ask снизу bestBid+1; invalid nonpositive side не
котируется. Desired quotes не пересекаются между собой. Long overflow вызывает exception;
Quote Manager переводит gateway в fail-closed kill state.

Для рынка10000/10002 desired bid/ask: inventory0 →9999/10003,
+40 →9998/10002, −40 →10000/10004. Для10000/10003 midpoint10001.5
даёт outward9999/10004, полтика не теряется.

InventorySnapshot включает весь outstanding BUY/SELL без netting и managed leaves текущего
слота. Desired quantity — **total одной управляемой котировки**, не дополнительная заявка:
BUY capacity=maxPosition−position−(outstandingBuy−managedBuy); SELL аналогично.
Выделение managed части позволяет удержать уже существующий BUY5 при position95 без
второго New. Чужой outstanding BUY5 при position95 полностью исключает новый BUY.
Snapshot не освобождает reservations. Реальный New разрешается только свободному слоту
после terminal state/pending resolution и вновь проверяется atomic risk.reserveNew.

## Quote Manager и guarded gateway

Один owner thread для manager, ledger, exchange и simulation; новых threads/locks нет.
Dedicated Risk Manager с нулевыми initial cash/position и пустым order history при создании.
Публичные immutable desired/workingRoots/snapshot отделены от authoritative OwnOrder.

- По одному managed root на сторону. Pending New, queued request, pending Cancel и unknown
  send outcome занимают слот. Повторный timer не создаёт второй New/Cancel.
- Requote: price difference>=2 ticks, quantity change, потеря passivity или отсутствие desired
  → Cancel; только подтверждённый terminal outcome → новый New. Pending Cancel остаётся
  исполняемым и полностью резервируется; partial/full fill не теряется.
- Кроме observed-market passivity, новый quote не может пересечь **старую собственную
  противоположную** active/pending quote. Независимые Cancel Acks не создают self-cross.
- Все команды идут через прежний GatewayControl. Strategy ждёт available tokens вместо
  бесконечной локальной очереди. Если submit всё же дал QUEUED/UNKNOWN, слот удерживается.
  Gateway final admission/deadline/risk проверяются как прежде; общий bucket5/10msg/s
  применяется к New и Cancel. Kill emergency cancels используют прежний budget/retry policy.
- Stale/not-ready убирает desired quotes и запрашивает отмену working orders; pending New
  остаётся обязательством до Ack/authoritative outcome. Никакой отмены по timeout не выводится.
- Reconnect/reconciliation не дают resume автоматически. Требуется прежний explicit
  `GatewayControl.reset(ResetAuthorization)`; authorized=true — учебный trusted fixture.

`MatchingExchange` — OrderGateway mock. submit проверяет reservation capability, final
observed passivity/freshness и bounded send queue1024, затем записывает команду и возвращает
send outcome. Receipt/ack происходит позже через receiveNext/receiveAll. Callbacks под risk
monitor запрещены и не выполняются. UNKNOWN намеренно может дойти до exchange.
receiveLast — только fixture задержки независимых orders; собственную chain нельзя переставлять.

## Executions, cash, reconciliation

Только `MatchingEvent.Traded` преобразуется в подтверждённый native `OrderUpdate.FILL`.
Market observation или касание цены не меняет inventory/cash. New Ack и Cancel decrement
также приходят из matching events; full-fill/cancel race заканчивается Cancel Reject.
Stable execution ID включает matching event/order IDs. Exact duplicate ничего не меняет,
conflicting payload блокирует gateway. Checked accounting candidate готовится до передачи
уникального execution в existing tracker/risk; затем сверяются positions и публикуется ledger.

`StrategySnapshot` read-only:

| Поле | Единицы / правило |
|---|---|
| cash | half-tick × share, BUY отрицательный / SELL положительный поток |
| position | signed shares |
| midPrice | half-ticks; 0 до первого market snapshot |
| markToMarketPnL | cash + position×midPrice, half-tick × share, zero initial state, без fees |
| totalBuyQty / totalSellQty | подтверждённые cumulative shares |
| fillCount | число уникальных own execution events, не количество shares |
| quoteUpdates | New requests, admitted как SENT/QUEUED/UNKNOWN |
| riskRejects | rejects, возвращённые gateway с RISK_REJECTED |
| cancelRequests | admitted strategy Cancel requests; emergency cancels gateway сюда не входят |
| negativeMarkouts | число fills с отрицательным signed price markout на **первом следующем market update** |

Один matching price tick=одна currency unit этого fixture. В Risk Manager integer ticks
передаются BigDecimal и точно масштабируются его прежним MONEY_SCALE10000. Risk money
и half-tick accounting напрямую не складываются. Для перевода cash/PnL snapshot в tick×share
разделить на2; прибыльность не выводится из fillCount или standalone cash.

Reconciliation проверяет согласие known CumQty/cash и всей authority. Если missing fills
изменили CumQty, нужен trusted ordered список executions **с ценами** вместе с authority.
Candidate ledger дедуплицирует их и проверяет ID/side/symbol/exchange ID/limit price, а суммы
приращений CumQty должны точно совпасть. Только успешный atomic risk reconciliation позволяет
commit ledger; status-only authority не придумывает cash. Late duplicate recovery fill не
применяется повторно к risk. Смена/correction уже учтённого execution не поддерживается:
система остаётся заблокированной до отдельного восстановления.

Exchange fixture умеет удержать confirmations при разрыве связи, сохранив matching authority
и реальные priced executions. После согласованной authority и accounting reports возобновляются;
торговля всё ещё требует authorized reset. Это in-memory authority fixture, не сетевой resend engine.

## Сценарии и проверки

25 tests покрывают required quotes, odd midpoint, отрицательный skew, bounds/overflow,
outstanding/managed capacity, requote threshold, pending New/Cancel races, independent Acks,
dedup/conflict, kill/stale, throttle, risk rejects, unknown New/Cancel, priced recovery и reset.

S1–S3 выполняются дважды под FIFO и Pro-Rata; сравниваются exact matching batches/trades,
native execution reports, strategy snapshot, position/cash/PnL и final book. Existing journal
replay подтверждает OwnOrder state. Exact reconstructed L3/FIFO и L2 сравниваются с engine;
risk worstLong<=100 и worstShort>=−100 проверяются по ходу simulation.

| Сценарий | Детерминированный результат |
|---|---|
| S1 Stable, 5 alternating BUY/SELL quote fills по10 | buys50/sells50, position0, cash/MTM +400 half-tick×share = +200 tick×share |
| S2 Falling reference price, executions нашего BUY | position достигает100 и больше не увеличивается; skew сдвигает quotes, MTM отрицателен |
| S3 BUY10@9999, затем mid9981 | cash−199980, position10, MTM−360 half-tick×share = −180 tick×share, negativeMarkouts1 |

Также проверена симметричная adverse SELL, реальный partial BUY при position95 + BUY5
и отсутствие synthetic fills при observed touch/noncrossing aggressor.

Observed reference market — экзогенный input стратегии; execution mini-book содержит наши
котировки и явно поданные external orders. Полная ambient depth/другие venues не моделируются.
External limit aggressor действительно проходит через прежний MatchingEngine; его residual
отдельно отменяется. Результаты относятся к этому synthetic fixture, не к реальной доходности.

Pure evaluate O(1), slot actions/own-cross scan O(N); ledger candidate O(F) и markout O(Fpending),
плюс прежние risk/tracker/matching copy costs. Histories/orders/executions in-memory на весь
epoch, без durable strategy checkpoint; полный deterministic replay восстанавливает simulation.
Overflow/protocol inconsistency fail closed, VM/resource rollback не обещается. Новых sockets,
JMH/benchmarks, fees, latency/slippage/queue-probability models и прибыльностных обещаний нет.
Правила округления — [Java21 Math](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Math.html).
