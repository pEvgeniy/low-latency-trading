# LLT-024.2 — History Growth Profiling

## Вывод

Рост стоимости действительно связан с накопленной историей при постоянной активной
книге. Подтверждены четыре источника: `MatchingEngine.State.copy` копирует historical
ID/request sets, risk копирует account bindings, strategy ledger копирует fills и
awaitingMarkout, tracker многократно сканирует все исторические orders для readiness.
Полное копирование tracker и full New/report accounting на этом пути уже отсутствуют.
GC усиливает отдельные задержки, но рост наблюдается и без GC.

Business sources не менялись: измерен commit **daff4a20** после incremental New
accounting. В этом эксперименте оптимизации не выполнялись; production correctness
checks не отключались. Отдельный javaagent используется только для диагностики.

## Основные измерения

History = число полностью исполненных own New orders до измеряемого участка.
Одна измеренная операция — один marketable New→ACK→fill с доставкой market data и
own reports, risk/gateway/strategy ledger updates. Начальная активная книга всегда
две external заявки на двух уровнях, без активных own orders. History0 — уже seeded
книга, а не пустая JVM. Все заданные N чётные: перед измерением position0, после
одного cycle position±1. Сторона/цена/qty одинаковы во всех основных точках.

| История N | Median cycle, µs | Allocations/cycle, B | Диапазон времени 9 samples, µs |
|---:|---:|---:|---:|
| 0 | 47,2 | 27448 | 30,1–64,8 |
| 256 | 83,8 | 77392 | 66,9–147,1 |
| 512 | 154,5 | 128128 | 95,1–231,8 |
| 1024 | 279,5 | 229536 | 228,0–375,0 |
| 2048 | 361,6 | 432320 | 260,7–514,4 |
| 4096 | 668,0 | 837856 | 611,7–905,4 |
| 8192 | 1915,5 | 1648896 | 1400,1–2746,5 |

Это три независимые timing JVM, по три fresh fixtures на размер; сначала median
трёх repeats внутри JVM, затем median трёх fork medians. Каждый sample измеряет
**ровно один** cycle: история явно растёт N→N+1, внутри sample нет скрытой серии.
Для следующего sample строится новое состояние, без rollback/reset предыдущего.
History sizes перемешаны reproducible seed по repeat/fork, подготовка не измеряется.

Allocations почти линейны: descriptive OLS slope **197,99 B на историческую заявку
на следующий cycle**, R²≈0,9999998. Время тоже имеет сильный тренд: slope≈0,219 µs/order,
R²≈0,968. Это описание семи точек, не доказательство Big-O и не закон для любых N;
разброс wall time существенный, линейный intercept времени отрицателен и физически
не интерпретируется. Экстраполировать модель за8192 или считать все задержки одним
точным коэффициентом нельзя. Во всех63 основных timing cycles GC count delta0.

Это отдельный capacity experiment с fixed-prehistory, а не прежняя средняя стоимость
2048event trace с warmup256. Здесь нет offered10k schedule, поэтому scheduled
latency/устойчивые10000events/s/target tails из этой таблицы не следуют. p99 по9samples
не оценивается. Per-event ThreadMXBean CPU слишком груб в этой Windows/JDK среде: median
0 для коротких samples не означает нулевой CPU. Основная таблица использует wall time.

## Разложение по компонентам

Ниже **диагностические exclusive wall times/allocations**, median3 repeats одной JVM
`stages-1` с agent-v2. Nested instrumented children вычтены; это не CPU samples.
Таймеры, instrumentation, другое inlining/escape analysis и JVM noise влияют на
абсолютные числа. Их нельзя выдавать за точные production CPU percentages или
смешивать с чистыми timing medians. Medians групп не обязаны суммироваться в median
whole cycle. Методные inclusive/exclusive rows сохранены отдельно.

| Группа | N0, µs | N8192, µs | N8192, allocated B |
|---|---:|---:|---:|
| Risk, без вложенных accounting/tracker/matching | 18,4 | 201,7 | 394432 |
| Gateway, без вложенных компонентов | 11,2 | 11,5 | 368 |
| Gateway scalar telemetry | 0,30 | 0,20 | 0 |
| Matching: State.copy | 2,3 | 575,6 | 788864 |
| Matching: остальные операции | 18,0 | 21,7 | 7144 |
| OwnOrderTracker, включая reconciliation scans | 12,9 | 470,9 | 2600 |
| Tracker.copy | 0 | 0 | 0 |
| Risk accounting | 9,9 | 10,4 | 928 |
| StrategyLedger.copy | 0,3 | 358,4 | 393456 |
| Strategy: остальные операции | 2,2 | 10,3 | 49360 |
| Snapshots/diagnostics | 9,2 | 11,5 | 8400 |
| ExecutionJournal fork + append | ≈0,2 | ≈0,3 | 144 |
| Matching invariants | 0,5 | 0,7 | 264 |
| Delivery/adapter, без вложенных компонентов | 6,5 | 12,7 | 3224 |

На N8192 метод reservePreparedNew выделяет exclusive393520B; его единственная
растущая коллекционная копия — `new LinkedHashMap<>(accountsByRoot)`.
Matching copy788864B и ledger copy393456B также прямо соответствуют growing copies
в коде. Кроме ledger.copy, fill добавляет в только что скопированный awaitingMarkout
и может увеличить его backing array; это учитывается в StrategyOther, не потеряно
между компонентами. Точный object layout/node size здесь не измерялся.

На один cycle диагностикой подтверждены:

- Matching State.copy1 и StrategyLedger.copy1.
- tracker.reconciliationRequired11, плюс validateCommand1 с ещё одним полным scan.
  На N8192 это около389µs и72µs соответственно в диагностическом запуске. Healthy
  terminal orders не исключаются из этих scans, хотя активных own orders0.
- ExecutionJournal.copy3 — O(1) handle forks, суммарно72B; append3 ещё72B.
- Tracker.copy0, full accounting calculator0, risk.snapshot0, GatewayControl.status0,
  ExecutionJournal.entries0 в измеренном cycle. Они не маскируются под O(1) counters.
- Snapshot group содержит27 вызовов в основном market-data/book view/snapshot,
  но активный book размером2; allocations8400B остаются постоянными по истории.
- Matching.verify1 на cycle, полный SimulationInvariantChecker/replay0 внутри phase.

Первый pilot `stages-0` инструментировал также record RequestKey.hashCode на каждом
элементе set: это создавало O(N) observer overhead. Pilot raw/original agent сохранены,
authority проверена, его stage timings исключены через [exclusions.json](exclusions.json).
agent-v2 не ставит hooks на эти record methods. Основные timing JVM были без агента;
для них повторные measurements не потребовались. Agent использует bundled JDK ASM
только в отдельном diagnostic jar с add-exports; dependencies в Gradle не добавлены.

## Gateway Status и snapshots: отдельные read-only controls

После основного cycle/checkpoint на том же fixture, уже с historyN+1, выполняются
32 одинаковых запроса, без добавления событий. Размеры всех14 коллекций до/после
controls совпадают. Object results передаются volatile sink. Эти queries не
включены в основную стоимость одного New cycle.

| Query | History1, µs/query | History8193, µs/query | B/query при8193 |
|---|---:|---:|---:|
| gateway.status | 0,58 | 34,73 | 128 |
| risk.snapshot | 0,47 | 1058,00 | 918272 |

gateway.status не копирует orders, но readiness вызывает полный reconciliation
scan, поэтому time растёт при постоянных128B. risk.snapshot копирует растущие
orders/reservations maps. Если вернуть частые full snapshots, они снова станут
дорогими. В текущем New cycle их нет: это контроль потенциальной стоимости, не
объяснение фактически наблюдаемого allocation slope.

В raw есть также exploratory scalar query loop (0B/query, около125–141ns/pair).
Его returned values не переданы sink, а loop допускает JIT оптимизации/coarsening;
эти времена **не используются как доказательство standalone query latency**.
Фактические scalar вызовы в диагностическом cycle отдельно видны в methods.csv.
Snapshot control times также имеют значительный шум/GC/JIT effects и не монотонны
во всех точках; их allocation growth и факт отсутствия в cycle надёжнее timing fit.

## GC: усилитель, а не исходная причина

Отдельный `gc-0`, без javaagent, с programmatic JFR. После fixed-history точек
подготовлен fixture8192; измерены512 последовательных cycles. Эта дополнительная
серия **растущая**: каждый row содержит точную историю8192..8703, финал8704. Она
не подмешана в основную таблицу фиксированных histories. Подготовка, checkpoint,
heap snapshots/authority и export исключены из cycle durations.

- За512cycles выделено863831040B (≈864MB decimal); сумма measured cycle wall≈1,043s.
- По пересечению JFR HistoryCycle с root GCPhasePause:6 samples с pause,
  median≈5,071ms, max≈5,265ms;506 без pause, median≈1,948ms, max≈3,186ms.
- Суммарное пересечение pause intervals≈15,30ms, около1,47% measured wall серии.
  Intervals объединены для исключения double count. Custom event чуть шире внутреннего
  таймера, timestamp parsing имеет microsecond resolution; это оценка overlap.
- Время коллектора из MXBeans не приравнивается к STW. Используются JFR pause
  intervals; whole concurrent collection duration не считается задержкой owner.

Это прямое свидетельство усиления отдельных stalls GC pause и association с
большим allocation rate. Нельзя весь gap между группами приписывать только GC:
history понемногу растёт, есть OS/JIT noise и более широкие event boundaries.
Главный history trend уже присутствует в63 timing cycles с GC delta0; устранение
allocations важно для stalls, но одними JVM flags копирование/сканирование не убрать.

## Проверка гипотез и следующий шаг

| Гипотеза | Результат |
|---|---|
| Примерно линейный рост с history.size | Подтверждён на0..8192: allocations почти строго линейны, wall time шумнее |
| Слишком частые служебные snapshots | Full risk/status snapshots не вызываются в New cycle; book snapshots частые, но constant-sized. Controls показывают цену возврата full snapshots |
| Journal/tracker копируют историю | На данном пути опровергнуто: tracker.copy0, journal forkO(1). Tracker всё ещё сканирует историю |
| GC усиливает задержки | Подтверждено пересечениями pause и cycles в отдельной явно growing серии; основной рост есть и без GC |
| Полная проверка инвариантов выполняется на event | Matching.verify действительно на каждой команде, но обходит только2 активных nodes. Full cross-system checker/replay находятся вне measurement |

Подтверждённый небольшой следующий кандидат — bindings copy в New: он уже не
нужен для расчёта delta, но удалять его можно только с сохранением atomic rejection,
ownership и account binding semantics. Более крупный источник allocations —
historical sets в matching.copy; отдельно существенны ledger copies и tracker gates.
Это рекомендации для отдельных correctness-first изменений, не выполненные fixes.

## Воспроизводимость и проверки

- Frozen business sources побайтово равны sources последней оптимизации и HEADdaff4a20.
  Main не менялся. Новые файлы только performance/performanceTest и docs/agent tools.
- `validation.log`: system build/preparePerformance/simulationDemo/verifyIsolation PASS,
 92tests без failures/errors/skipped. JUnit XML в tests/, totals в verification.json.
 R1–R4 сохранили прежние checksums. Новые tests проверяют точные размеры0/4/16,
 ростN→N+1, byte equality authority прежнему BenchmarkRunner W2 и отсутствие double
 count nested allocations в diagnostic counters.
- Для каждого sample после измерения выполняется прежний полный system checker:
 exact L3/L2/FIFO, lifecycle/risk, independent BigInteger ledger, full journal replay.
 126 authority binaries (включая21 исключённого pilot) проверены; для одного N все
 repeats/JVM/modes дают одинаковый SHA-256. Между разными N checksum закономерно иной.
 Приняты105 fixed-history samples:63 timing,21 corrected stages,21 JFR/off-agent.
 Дополнительно512 GC-growth cycles с полным финальным checkpoint.
- Все14 tracked collection sizes проверены before/after; контролями подтверждено
 отсутствие дальнейшего роста. Фактический N — own_orders, а не journal.size3N.
- Before each JVM5 disposable histories2048+one cycle, без shared business state.
 HeapXms256m/Xmx768m, без System.gc/принудительной чистки/reset и изменения JIT flags.
 Один trading owner, FIFO, один instrument/account; deterministic synthetic trace.
 Clock фиксирован0 для одинаковых freshness/deadline/token conditions; offered-rate
 scheduling и benchmark telemetry histograms этого harness не измеряются.
- Прочие tests/benchmark CPU loads не запускались одновременно с измерениями.
 Preparation и post-check allocations могут влиять на heap/GC/caches последующего
 sample: это ограничение, а не утверждение об абсолютно изолированном состоянии heap.
 JFR/agent modes отделены от основных timing runs. Девять samples — ограниченная
 evidence base; steady-state production capacity не объявляется.

Из корня, всегда в **новый** run directory:

```powershell
.\gradlew.bat :trading-system:build :trading-system:preparePerformance :trading-system:simulationDemo
python docs/experiments/trading-system/history-growth/run.py capture --output <NEW-RUN-DIR>
python docs/experiments/trading-system/history-growth/run.py run --output <NEW-RUN-DIR> --kind stages --fork 0
# Timing --fork0,1,2 последовательно, затем:
python docs/experiments/trading-system/history-growth/run.py run --output <NEW-RUN-DIR> --kind gc --fork 0
python docs/experiments/trading-system/history-growth/analyze.py <NEW-RUN-DIR>
```

Current capture helper собирает исправленный agent. В этом сохранённом run original
pilot использовал agent.jar; corrected stages-1 — agent-v2.jar. Оба sources/jars/
manifests/compile commands сохранены. Raw не перезаписывать. Javaagent требует именно
JDK с bundled internal ASM/add-exports; это инструмент данного локального эксперимента,
не переносимая production dependency или штатный runtime flag.

Данные: [summary](summary.csv), [all samples](all-measurements.csv),
[exclusive stages](stage-groups.csv), [methods](methods.csv), [controls](controls.csv),
[GC rows](gc-growth.csv), [analysis](analysis.json),
[JFR](raw/gc-0/profile.jfr), [JFR export](raw/gc-0/events.json).
