# LLT-024.2 — Full trading pipeline performance

По прямому запросу пользователя Codex реализует отдельные `performance`,
`performanceTest`, `performanceJmh` source sets внутри `trading-system`.
Main остаётся JDK-only, три Gradle modules сохранены, labs не подключаются.
Статус измерений и ограничения: [analysis](analysis.md).
[Linux VM и SSH](../../../environment/linux-vm.md).

[Согласованный практический ориентир](targets.md): устойчивые10000events/s,
средняя стоимость<100µs с запасом, scheduled p99<1ms, без растущего lag и потерь.
Это цель; короткие A/B не доказывают её достижение.

С 13 ноября harness по умолчанию читает scalar gateway telemetry без полных snapshots.
Для прежнего поведения в A/B: JVM property `-Dllt.snapshotTelemetry=true`;
вариант сохраняется как `telemetry=full-status|scalar` в summary.properties.
[Первый короткий опыт и ограничения](../2026-11-13-telemetry-step1/README.md).
Архивные серии до этого изменения сохраняют прежнюю telemetry.

Следующий точечный шаг: [один business snapshot в gateway admission](../2026-11-13-snapshot-step2/README.md).
Там сохранены отдельные compiled before/after, JFR и парный W2/DIRECT опыт на2048 events.

[Шаг3: readiness/reconciliation checks gateway](../2026-11-13-gateway-gates-step3/README.md)
содержит следующий парный опыт с теми же параметрами и сохранёнными compiled variants.

[Шаг4: direct reconciliation query tracker](../2026-11-13-tracker-view-step4/README.md)
проверяет удаление detached view/list при сохранении сканирования и прежнего owner contract.

[Шаг5: immutable journal prefix для candidates](../2026-11-13-journal-step5/README.md)
убирает копирование всей истории из tracker.copy, сохраняя изоляцию веток и replay.

[Проверка JVM warmup](../2026-11-13-warmup-check/README.md):256events не доказывают
steady state. Дополнительные disposable traces при одинаковом fresh business state
изменили время в худшую сторону; причины требуют отдельного анализа. Новый opt-in
WarmupComparisonMain и windowEvents counters доступны в performance source set.

[CPU/JIT diagnostics](../2026-11-13-warmup-diagnostics/README.md) отделяют measured
owner CPU от setup/oracle. Чистые JFR on/off controls воспроизвели slowdown;
основные owner samples —tracker copies,risk calculation иcommit. Причина cold/warm
разницы не доказана;C1-only хуже ине принят как runtime configuration.

[Шаг6: transaction counts иbindings publication](../2026-11-13-bindings-step6/README.md)
подтвердил миллионы entries,обрабатываемых на trace. Убраны две копии bindings
изrisk.commit;основной A/B выполнен на warmed fresh-state repetitions без transaction timers.

[Шаг7: prepared reports](../2026-11-13-report-step7/README.md) убирает полный tracker
copy на native/FIX report,сохраняя preview accounting иfailure atomicity.
Стоимость accounting по всей истории пока сохраняется.

[JFR текущего commit686b5103](../2026-11-13-jfr-current/README.md) выделяет CPU/
allocation sites внутри поздних measured phases:пересборка accounting —основной
источник;QuoteManager.inventory также продолжает создавать полный risk snapshot.

[Шаг8: narrow inventory read](../2026-11-13-inventory-step8/README.md) убирает этот
snapshot caller,сохраняя immutable Exposure/read monitor. Контрольный JFR подтвердил
его отсутствие в measured W2;основной accounting recalculation остаётся.

[Шаг9: incremental accounting reports](../2026-11-13-accounting-step9/README.md)
заменяет report full scans наbefore/after delta сchecked arithmetic,private owner-held
maps иfull immutable snapshots. Conservative fallback сохраняет ordered overflow checks.
New reservations иreconcile продолжают использовать полный calculator.

[Шаг10: New reservation без tracker.copy](../2026-11-13-new-tracker-step10/README.md)
заменяет копирование tracker indexes подготовленной New транзакцией с owner/version
validation. Полный New accounting и копирование account bindings сохранены.
Warmed A/B: 565→388 µs/event, 699→503 KB allocations/event; цель пока не достигнута.

[Шаг11: incremental New accounting](../2026-11-13-new-accounting-step11/README.md)
заменяет полный пересчёт истории при New обновлением одной cell и scope totals.
Limits проверяют подготовленные значения до mutation. Warmed A/B: 406→325 µs/event,
502→279 KB allocations/event. Bindings copy и рост других histories остаются.

[History Growth Profiling](../2026-11-13-history-growth/README.md): отдельные
prepared histories0..8192, по одному New→fill cycle без измерения setup.
Подтверждены matching/ledger/bindings copies и повторные tracker scans; linear
allocation slope≈198B на historical order/cycle. Agent stages и GC/JFR отделены
от timing JVM. Business sources и существующие checks не менялись.

[Шаг12: New bindings без history clone](../2026-11-13-new-bindings-step12/README.md)
добавляет один account binding после успешных проверок под прежним monitor.
Warmed A/B:285→246µs/event,279→217KB allocations/event; приhistory8192 метод
reservePreparedNew выделяет168B вместо393520B. Unknown-send/concurrent duplicate
и прежние correctness contracts сохранены; остальные hotspots не менялись.

[Шаг13: matching history delta](../2026-11-13-matching-history-step13/README.md)
сохраняет active-book copy, но откладывает вставку одного request/ID до успешного
commit вместо копирования usedIds/requests. W2 A/B:246→207µs/event,218→94KB/event;
State.copy приhistory8192:788800→1864B. Late-failure atomicity/dedup/outbox/replay
проверены; ledger и readiness остаются следующими независимыми задачами.

[Шаг14: prepared ledger fill](../2026-11-13-ledger-step14/README.md) убирает
ledger.copy из обычного fill, сохраняет dedup/pending markouts и isolated copies
для market/recovery. W2 A/B:242→206µs/event,94→27KB allocations/event; history8192
cycle469→26KB. Timing шумный, last window after хуже before; CPU growth не устранён.
Readiness scans остаются следующим P1.

[Шаг15: incremental unresolved count](../2026-11-13-readiness-step15/README.md)
убирает scans из11readiness queries иcommand guard, сохраняя bulk recovery иexact
flag semantics. Unpaced W2:190→22µs/event; paced average≈100µs — floor offered10k.
Scheduled p99≈1,31ms, long-run target ещё открыт. JFR выявил отдельный polling-loop
lambda allocation hotspot harness; его исправление не смешивалось с readiness.

## Что исполняется

`TradingBenchmarkMain → BenchmarkRunner → SimulatedTradingClient → QuoteManager /
PreTradeRiskManager / GatewayControl → BenchmarkMode → BenchmarkExchange →
SimulatedExchange / MatchingEngine → ITCH + OrderUpdate → клиент`.
SimulationScheduler не участвует. Main components LLT-024.1 не продублированы.
Post-drain oracle использует прежний exact checker, включая independent BigInteger ledger.
Harness остаётся в package org.hft.simulation, чтобы переиспользовать package-private
client/exchange adapters без открытия mutable runtime state наружу.

| Mode | Processing owners | Передача |
|---|---|---|
| DIRECT | один trading/matching thread | Java call; response применяется после возврата guarded send |
| SPSC | trading + matching | две bounded object-payload SPSC queues, release/acquire |
| AERON_IPC | trading JVM + exchange JVM | aeron:ipc, streams24021/24022, driver встроен в trading JVM |

SPSC — самостоятельный port LLT-005 protocol: прежняя queue принимает только
два long, что не соответствует immutable command/publication payload. Нет shared sources,
project dependency, alias или автоматической синхронизации с labs. Capacity1024 по умолчанию.
Ring operations O(1), bounded; producer release/consumer acquire публикует payload,
consumer release/producer acquire разрешает reuse, cell обнуляется до release.
Safely publish queues; ровно один producer/consumer на направление. Payload после offer immutable.

Aeron1.50.4 / Agrona2.4.0 / HdrHistogram2.2.2 изолированы в performance graph.
IPC term1MiB, SHARED driver threading; threads агента Aeron дополнительные к двум
business owners. Thread affinity не назначается. Idle: application busy spin,
driver defaults. FragmentAssembler собирает сообщения. Encoding и decoding входят в стоимость IPC;
wire v1 — lab DataInput/DataOutput, строки/objects выделяются, это не SBE throughput claim.

| Workload | Вход и работа |
|---|---|
| W1 | Предсозданные synthetic ITCH CancelPartial для двух seeded public orders → decode/L3 → L2 → InventoryAwareStrategy; отправок нет |
| W2 | Alternating BUY/SELL New1share, пересекающие внешнюю ликвидность → настоящий risk/gateway/matching → fills/accounting |
| W3 | Alternating external aggressors1share → matching publications → client book → прежняя market-making strategy/quote manager → risk/gateway → собственные resting quotes и реальные fills |

Seed2402 выбирает начальную сторону; все choices материализованы до warmup.
Seed book9990/10010, по1млн shares. W3 external commands проходят тот же transport
как симулятор управляемых arrivals; это отдельные externalCommands, не ordersSent.
При asynchronous feedback стратегия видит доставленное состояние; orders/fills могут
различаться при одинаковой exogenous trace. Равенство authority проверяется при одинаковых
accepted commands; режимы overload не обязаны давать одинаковые fills.
W1 не использует транспорт в timed path: сравнение mode здесь контроль overhead,
не измерение стоимости передачи. Начальный FIFO; PRO_RATA отдельный параметр.

Capacity profile: bucket1_000_000/1_000_000s⁻¹. Operational:5/10s⁻¹.
Все проверки/резервы остаются, risk position/order limit100shares. Никакого bypass.
QuoteManager при отсутствии tokens может вообще не создать команду: это
`throttledDecisions`, не transport rejection. W2 может заполнить gateway queue32;
неотправленные команды по TTL250ms получают LocalNotSent. Это учитывается отдельно.

## Метрики и границы

Плановые arrivals `start + index*1e9/rate` неизменны, независимо от progress.
Source producer логически open-loop: тот же trading thread догоняет неизменное расписание,
не сдвигает due times при задержке. Внешнего producer thread нет; долги расписания отражаются
в ingress/scheduledFullCycle, а не скрываются переносом next deadline. Rate0 — unpaced.
Конечная trace хранится заранее; memory bound на вход — count. После input — bounded drain60s.
Нет coordinated-omission correction поверх настоящих due times.

| Metric | Границы, denominator |
|---|---|
| ingress | scheduled arrival → source reception; W3 reception — exchange response arrival в trading JVM |
| book | decode/apply одного доставленного ITCH packet; W1 один packet/source event |
| l2AndStrategy | L2/exogenous filtering, market observation/accounting prep и strategy evaluation; не pure evaluate() |
| riskGateway | strategy boundary → фактический guarded dispatch; W2 от начала source handling |
| decision | reception → последний dispatch решения; если команды нет, до конца evaluation |
| tradeRoundTrip | перед mode.offer → применение всего response batch и own accounting в trading JVM |
| fullCycle | reception исходного решения → подтверждение команды с accounting |
| scheduledFullCycle | исходный planned arrival → то же подтверждение; сохраняет ingress debt |
| requestQueue | enqueue → начало matching; доступно внутри одной JVM, для IPC n/a |
| matching | duration exchange processing, измеряется целиком matching owner; содержит publication adapter/archive |
| transportRoundTrip | round trip до response arrival минус server-local processing duration; включает codec/обе передачи/polling; не one-way latency |

FullCycle/RTT samples относятся к **command response**, в том числе New Ack без fill
и Cancel; поздний fill пассивной заявки не считается вторым completion этой команды.
`fills` отдельный счётчик уникальных execution updates. W1 RTT/fullCycle n/a.
Сырые nanoTime разных JVM никогда не вычитаются. Histogram range120s,3significant digits,
owner-confined; overflow/отрицательные интервалы завершают run ошибкой.
CSV unitsμs, hgrm полный percentiles. При probes=false нет hist samples/t3 callback;
корреляция/основные timestamp boundaries сохраняются. Это минимальное instrumentation,
а не абсолютное отсутствие timer overhead.

summary.properties содержит offered/consumed/actual orders sent/completed/external commands,
dropped external, gateway/risk rejects, LocalNotSent, FULL attempts, max observed queue,
max outstanding, drain time, unique fills, GC count/collection millis, owner allocated bytes.
Поля `ordersSent`/`ordersCompleted` считают OrderCommand (New/Cancel/Replace), а не число
уникальных own orders и не число trades. W2 состоит только из New; W3 включает Cancels.
Queue high-water наблюдается polling, может пропустить краткий пик. Для IPC event occupancy
и one-way wait недоступны (`-1`), maxOutstanding — измеримый end-to-end backlog, не queue size.
Не подменять эти значения друг другом. DIRECT fullAttempts0, межпоточной queue нет;
response применяется из локального deferred outbox после guarded send.
Для Aeron `fullAttempts` считает все non-success offers (включая administrative/not-connected
returns), а не только BACK_PRESSURED. Отдельные return-code counters пока не собираются.

Allocations: trading owner bytes/offered source event, SPSC exchange owner отдельный файл,
IPC exchange owner `authority.bin.metrics`. MediaDriver/Aeron agents не входят в owner B/event.
GC count/time — JVM-wide; `gcCollectionMillis` не точная сумма STW pauses.
Для pause distribution и allocation stacks запускать отдельный JFR/GC diagnostic run.
JFR включает два JVM для IPC. Idle/start/finish overhead server counters может входить в delta;
не выдавать owner bytes за all-process memory traffic.
JFR recording охватывает весь процесс, включая startup/warmup и untimed final oracle;
allocation sample weights не являются точными measured-phase B/event. Для allocations
measured phase использовать owner deltas. Для полного разбора stacks:

```bash
jfr print --json --stack-depth 64 --events jdk.GCPhasePause,jdk.ObjectAllocationSample profile.jfr > events.json
python3 docs/experiments/trading-system/performance/analyze_jfr.py events.json
```

## Воспроизведение

```bash
bash gradlew clean build :trading-system:preparePerformance --console=plain
# Сначала correctness/build, затем последовательные JVM, больше нагрузок одновременно нет.
python3 docs/experiments/trading-system/performance/run.py --output /tmp/llt024-capacity \
  --profiles CAPACITY --probes true --trials 5 --count 2048 --warmup 256
# Operational отдельно
python3 docs/experiments/trading-system/performance/run.py --output /tmp/llt024-operational \
  --profiles OPERATIONAL --probes true --trials 5 --count 2048 --warmup 256
# Overhead: тот же workload/rate/count, probes off; это отдельная series
python3 docs/experiments/trading-system/performance/run.py --output /tmp/llt024-minimal \
  --profiles CAPACITY --probes false --rates 0 --trials 5 --count 2048 --warmup 256
# Controllable slow consumer, tiny bounded queues, separate diagnostic/stress series
python3 docs/experiments/trading-system/performance/run.py --output /tmp/llt024-overload \
  --profiles CAPACITY --probes true --workloads W3 --rates 0 --capacity 2 \
  --exchange-delay-nanos 1000000 --count 2048 --warmup 64 --trials 5
# Отдельный diagnostic run, не смешивать с baseline latency
python3 docs/experiments/trading-system/performance/run.py --output /tmp/llt024-jfr \
  --profiles CAPACITY --probes true --workloads W3 --rates 0 --diagnostic --trials 1
```

Runner пишет command/exit/stdout, environment/topology, source snapshots+SHA256,
summary.csv и tables.md с median[min..max] по независимым trials. Source snapshots/raw
после запуска не редактировать. Без Git checkout SHA manifest фиксирует точные sources,
git-head capture может быть недоступен. Для raw JSON JMH и GC profiler:

```bash
JAVA=$(cat trading-system/build/performance-java.txt)
CP=$(cat trading-system/build/performance-jmh-classpath.txt)
"$JAVA" -Xms256m -Xmx768m -cp "$CP" org.openjdk.jmh.Main \
  'org.hft.simulation.PipelineMicrobenchmarks.*' -f 3 -wi 3 -i 5 -w 1s -r 1s \
  -prof gc -rf json -rff /tmp/llt024-jmh.json
```

JMH: orderBookApply —2Replace/op normalization, strategyEvaluation — pure evaluation,
riskReservation — reserveNew, matching — настоящий engine.apply с FIFO/PRO_RATA.
Risk/matching fixtures создаются в invocation setup вне timed operation. **GC profiler
считает также fixture allocations**: его B/op для этих двух методов нельзя назвать
reserve-only/match-only allocation. Для E2E использовать owner deltas/JFR. Microbenchmarks
не доказывают p99.9 полного pipeline. JIT результаты возвращаются JMH и наблюдаемы.

## Ограничения принятия

Matching копирует used IDs/requests; risk/tracker/accounting копируют истории.
Стоимость и allocations растут с history; warmup prefix сохраняется перед измерением.
Нет автоматического reset, незаметного pruning или изменения business semantics.
2048event trace даёт всего≈2 tail observations для p99.9 source metrics и ещё меньше
для command metrics; короткие runs — finite-history characterization, не steady-state
production baseline. Продолжительность и p99.9 evidence нужно оценивать по raw counts.
Stage6 не закрывается автоматически успешной компиляцией или красивым percentile.

Primary sources: [System.nanoTime](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/System.html#nanoTime()),
[HdrHistogram](https://github.com/HdrHistogram/HdrHistogram),
[Aeron publication/fragmentation/backpressure](https://aeron.io/docs/aeron/publications-subscriptions/).

## Isolated transport control

После завершения основного pipeline comparison добавлен TransportHandoffBenchmark:
8-byte sequence echo, один request in flight, без business work. SPSC token передаётся
по explicit ownership lease и не меняется до возврата Ack; IPC echo работает во второй JVM.
1000последовательных RTT каждого mode проверены unit test. Это отдельный component
benchmark, не W3; его average RTT не является E2E percentile под нагрузкой.

```bash
"$JAVA" -Xms256m -Xmx768m -cp "$CP" org.openjdk.jmh.Main \
  'org.hft.simulation.TransportHandoffBenchmark.*' -f 3 -wi 3 -i 5 -w 1s -r 1s \
  -prof gc -rf json -rff /tmp/llt024-handoff.json
```

GC profiler этого control считает caller JVM, включая его agents; peer JVM allocations
туда не входят. Full-pipeline allocation tables используют сумму business owners/offered
source count. Stage histograms имеют собственные sample populations; delayed gateway
dispatch отражается в fullCycle, а riskGateway stage probe относится к synchronous boundary.

## Финальная проверка после v14/v15

[Прогон a325552b: 50000 events, warmup и три JVM](../2026-11-13-final-a325552b/report.md).
754 test executions прошли. Unpaced mean — 17,40 мкс/event; scheduled p99 при 10000/s —
6,84 мс (5,23–9,26 мс), цель < 1 мс не выполнена в 9/9 late traces.
Correctness и отсутствие потерь подтверждены для всех 48 traces. Это серии с reset
состояния между traces, а не доказательство длительной стабильности или bounded heap.
