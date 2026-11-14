# LLT-024.1 — фактическая проверка 12 ноября 2026

> Этот отчёт фиксирует первоначальный integration run до нормализации структуры.
> Актуальные пути, команды и новые canonical hashes: [structure-verification](structure-verification.md).

## Что собрано

Все trading components физически находятся в `trading-simulation/components`.
66 прежних Java main sources перенесены с сохранением packages; 65 не имеют
содержательных изменений относительно исходного HEAD. Единственная изменённая
бизнес-реализация — `OrderLifecycleTracker`: account Halt сохраняет journal proof
для New, который заведомо не отправлялся. Этот случай и противоположный UNKNOWN
проверены отдельными regression tests, включая disconnect до LocalNotSent.
Исходные tests, исторические source/result archives и roadmap не изменены.

| Прежний компонент | Использование |
|---|---|
| OrderBook / BookSnapshot / L2Projection | Реальная клиентская ITCH reconstruction и exact structural checks |
| MoldUDP64 / ITCH / SessionReceiver | Decode synthetic bytes, gap/re-request/replay, A/B duplicate, bootstrap/rollover |
| OwnOrder / OrderLifecycleTracker / ExecutionJournal | Единственный production own-order lifecycle и journal/replay |
| FIX / OUCH codecs и adapters | Перенесены; прежние protocol regression suites проходят. E2E использует общую нормализованную OrderUpdate boundary |
| PreTradeRiskManager | Реальные reservations, accounting, send uncertainty и reconciliation |
| GatewayControl | Guarded sends, общий token budget, queue/priority cancels, kill и authorized reset |
| MatchingEngine / AllocationPolicy | Все simulated fills, FIFO и Pro-Rata, transactional engine/outbox |
| MarketMakingStrategy / QuoteManager / StrategyLedger | Прежние defaults, Cancel/Ack/New, skew/maxPosition, cash/markout/MTM |

Новых risk/matching/lifecycle/accounting implementations нет. Новый reference ledger
является независимым oracle, не источником production state. Новый exchange adapter
заменяет синхронную integration fixture только на scheduler delivery boundary.

Новый Gradle project: `trading-simulation`. Source roots: `components/<component>`
плюс `src/main/java`; dependency только `trading-orderbook`. Domain project компилирует
только relocated domain root. Legacy lab source sets используют те же физические
файлы по новым путям и сохраняют прежние classpath contracts.

13 новых main classes: `SimulationConfiguration`, `SimulationScheduler`,
`SimulationEvent`, `TradingSimulation`, `SimulatedExchange`, `SimulatedTradingClient`,
`DeterministicFaultInjector`, `SyntheticItch`, `ReferenceAccountingLedger`,
`SimulationInvariantChecker`, `CanonicalSnapshotSerializer`, `SimulationSnapshot`,
`SimulationDemo`. Два новых test files, 33 JUnit invocations.

Scheduler — bounded priority queue `(logical nanoseconds, enqueueSequence)`;
all downstream exchange/client deliveries возвращаются в single-owner event loop.
Limits, overflow и past scheduling проверяются до admission. Ошибка публикации
блокирует run/readiness и оставляет committed MatchingEngine outbox доступным.
Подробные контракты, complexity и навигация — [README](README.md).

## Scenarios

| Проверка | Результат |
|---|---|
| Scheduler ordering, past, advance, bounded drain, queue/event limit, time/sequence overflow | PASS |
| S1 полный Strategy → Risk → Gateway → Matching → ITCH/own reports → accounting | PASS под FIFO и Pro-Rata |
| S2 directional market, inventory skew, maxPosition 100 | PASS под обеими policies |
| S3 adverse selection и сохранение отрицательного MTM после reconciliation | PASS под обеими policies |
| Same-price external competitor: FIFO own fill 8, Pro-Rata own fill 2 | PASS |
| Duplicate fill через production dedup; ledger conflict/overflow | PASS |
| MD dropped tail + heartbeat, DELAY/reordering, replay и explicit reset | PASS |
| Pending Cancel + matching fill; authoritative остаток 6 снимается после Ack | PASS |
| Replace/fill race: CumQty 4 сохраняется, новый LeavesQty 2 | PASS |
| UNKNOWN принят биржей, Ack скрыт; command retransmission не повторяет matching | PASS |
| Bad reconciliation не освобождает reserve и не создаёт cash; priced recovery и late duplicate | PASS |
| Working/pending/queued orders + kill; queued New отбрасываются, priority cancels продолжаются | PASS |
| Reconnect и good reconciliation не дают ACTIVE; нужен authorized reset | PASS |
| Session rollover, bootstrap нового mapping, late old-session packet | PASS |
| Delivery overflow: fail closed и committed matching outbox сохраняется | PASS |
| ITCH recovery overflow; own stream gap и reconciliation | PASS |
| LocalNotSent proof через Halt, в том числе после disconnect; UNKNOWN без proof | PASS |

## R1–R4

Seed 2401, 10 000 исходных шагов на каждый run, queue capacity 30 000,
event limit 500 000, MD/own logical delivery delay 1/2 ns. Эти величины не являются
измеренными network latency. Два независимых чистых запуска каждой config
сверяются структурно, по ordered journals, canonical bytes и SHA-256.

| Run | Policy | Faults | Source steps | Processed events | Own fills | Exact replay / oracle |
|---|---|---|---:|---:|---:|---|
| R1 | FIFO | OFF | 10 000 | 42 506 | 102 | PASS |
| R2 | Pro-Rata | OFF | 10 000 | 42 506 | 102 | PASS |
| R3 | FIFO | ON | 10 000 | 42 529 | 102 | PASS |
| R4 | Pro-Rata | ON | 10 000 | 42 529 | 102 | PASS |

В R3/R4 фактически сработали MD drop/delay/duplicate, own duplicate, 2 UNKNOWN sends,
disconnect, kill, 1 failed reconciliation, 6 successful reconciliations/authorized
resets, 1 recovery request, 1 rollover и 1 rejected late old-session delivery.
Полные deterministic counters — в сохранённых state files.

| Run | SHA-256 canonical v1 |
|---|---|
| R1 | `2474b05a43e7c7a9c71df80d7a6d58c44f34079d94c9b24b38926990e4f6e806` |
| R2 | `1eed2306f3a848f550e4672fce680492b8c65df2abb4eb333c63b58155c1a40d` |
| R3 | `00830256a8cebfa995a37bfcb0fee2b2fbfef338c4c2ffad16922bac07dfbf82` |
| R4 | `09eee98f056241cf13f4ca7974fa966e62bae7ed1f0d0dc10749dea1faf067d2` |

Policy входит в canonical configuration. Равные economic results этой матрицы
допустимы: она не обязана различать allocations. Различие реальных FIFO/Pro-Rata
fills отдельно проверяет same-price competitor integration test.

## Independent accounting и итоговый state

Во всех R1–R4 independent ledger и production accounting совпали:

| Величина | Значение |
|---|---:|
| BUY / SELL quantity | 288 / 388 shares |
| Position | −100 shares |
| Cash | 2 003 132 half-tick × share |
| Exogenous final mid | 20 000 half-ticks |
| MTM | 3 132 half-tick × share |
| Unique own fills | 102 |
| Outstanding BUY / SELL | 10 / 0 shares |
| Outstanding risk notional | 1 000 100 000 risk units, MONEY_SCALE = 10 000 |
| Worst long / short | −90 / −100 shares |
| Unresolved orders / UNKNOWN / queued commands | 0 / 0 / 0 |
| Gateway | ACTIVE, connected, reconciled, tradingReady |

MD authoritative/reconstructed L3 и L2 совпали exactly. Итоговая книга:
BUY 10001: own ID 1000190, qty 10; BUY 9990: ID 1, qty 999579;
SELL 10010: ID 2, qty 999660. На каждом уровне orderCount 1.
Best bid/ask 10001/10010, spread 9 ticks. Logical final time 10002000001000 ns.
Exogenous pricing mid исключает свои quotes, поэтому отличается от полного public BBO mid.

Mark для independent MTM берётся из immutable market input, сохранённого рядом с
simulation state; production accounting mid/position/cash не используются как
ожидаемые значения oracle. Полные lifecycle journals проходят replay в прежний tracker.

## Команды и evidence

JDK процесса: Corretto 21.0.4; Gradle Wrapper 9.6.0, Windows.
`JAVA_HOME` задан только в вызывающем PowerShell процессе.

```powershell
$env:JAVA_HOME='C:\Users\progg\.jdks\corretto-21.0.4'
.\gradlew.bat clean build --console=plain
.\gradlew.bat :trading-simulation:simulationDemo --console=plain
```

Финальный clean build: **BUILD SUCCESSFUL**, 100 executed tasks, 1m 7s.
Demo: **BUILD SUCCESSFUL**, все R1–R4 exact replay/oracles PASS, 5s.
Длительности — только диагностика запуска, не trading performance.
`verifySbeDependencies`: effective Agrona 2.6.1 tool / 2.4.0 codec/Aeron isolation PASS.

| Suite owner | Tests | Failures / errors / skipped |
|---|---:|---|
| trading-orderbook | 104 | 0 / 0 / 0 |
| trading-market-data | 49 | 0 / 0 / 0 |
| trading-labs | 478 | 0 / 0 / 0 |
| memory-layout-lab | 10 | 0 / 0 / 0 |
| trading-simulation | 33 | 0 / 0 / 0 |
| Всего | **674** | **0 / 0 / 0** |

Сохранены [build log](verification/clean-build.log), [demo log](verification/demo.log),
[counts из JUnit XML](verification/test-counts.csv), [R1](verification/R1.state.txt),
[R2](verification/R2.state.txt), [R3](verification/R3.state.txt), [R4](verification/R4.state.txt)
и их `.sha256`. Полные canonical snapshots генерируются в
`build/reports/simulation/R*.canonical.txt` и заново создаются demo после clean.
Дополнительно SHA-256 проверен по фактическим canonical file bytes.

## Ограничения и следующий этап

FIX/OUCH wire hop целиком внутри E2E не реализован: используется общая нормализованная
OrderUpdate boundary, codecs/adapters проверены существующими suites. Поэтому
binary OUCH → этот E2E harness и полноценные FIX/SoupBinTCP sessions не объявляются
проверенными свойствами. Новых lifecycle tracker ради protocol adapters не создавалось.

Snapshot/reconciliation authority — доверенные in-memory сообщения. Нет durable
restart, реальных transport faults, комиссии, multi-symbol/account, concurrency или
production guarantees. Scheduler overflow аварийно завершает run; продолжение того
же aborted instance не поддерживается. JMH, profiling, CPU affinity и JVM tuning
не выполнялись. Gradle сообщает прежние deprecations, совместимость с Gradle 10 не проверялась.

Для LLT-024.2 логично отдельно согласовать E2E measurement boundaries и workload,
измерить queueing/response-time distribution, allocations/GC и recovery cost.
Переход к нему требует отдельного согласия пользователя.
