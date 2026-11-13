# LLT-024.2 — full pipeline performance, финальная серия002

12 ноября2026. Base Git:`ea3602095aa6f4d09210a3d28e41b17229e1ec72` + изменения Codex.
Точные sources/SHA256/commands находятся в каждой series; [контракт и воспроизведение](../performance/README.md).
[Linux VM / SSH / paths](../../../environment/linux-vm.md).

## Статус и контроль окружения

Реализованы DIRECT,2thread SPSC,2JVM Aeron IPC и W1/W2/W3 над прежним system runtime.
Main остаётся JDK-only,3Gradle modules, никакой зависимости от labs. Реализация выполнена
Codex по прямому запросу; это не самостоятельная работа учащегося.

Финальный clean build/replay: **691test executions, failures/errors/skipped0**.
R1–R4 exact replay/oracles и прежние canonical SHA-256 PASS.
[Build log](final-clean-build-002.log), [JUnit counts](windows-tests-002.csv).
8новых tests включают all workloads/modes,100000SPSC transfers, malformed wire,
DefinitelyNotSent, одинаковый W2authority, operational queue expiry и1000strict sequence
round-trips в thread/process echo. Main business logic не оптимизировалась.

Series001 сохранена как [exploratory CPU-contention report](report-contention-001.md).
При финальной проверке обнаружен собственный зависший java-version probe исходного sandbox
Gradle: он занимал около1logical CPU. Probe остановлен; **все367E2E trials и component JMH
повторены заново в002**. Старые raw/source artifacts не переписывались и в002 не агрегируются.
[Java idle preflight](java-idle-preflight.json) фиксирует нулевой CPU delta остальных Java
processes за2s перед повтором. Это не bare-metal isolation от всех OS/desktop activities.
Linux failures также получены до остановки probe: их причину нельзя приписать только Linux/Aeron.

Windows11 build26200, Intel Core i5-13600KF,14cores/20logical CPUs, Corretto21.0.4+7,
G1, Xms256MiB/Xmx768MiB; no affinity. [CPU](windows-cpu.json), [environment](windows-capacity-002/environment.json).
VirtualBox VM оставалась запущенной, guest tests/benchmarks к этому моменту завершены.
Hybrid CPU placement, частоты, thermal state и tiered compilation не фиксировались.

## Протокол и raw series

FIFO, seed2402,256unpaced warmup events в тех же JVM с полным drain; затем2048measured
source events. Histories не сбрасываются. Fixed due times сохраняют ingress debt;
CO correction поверх scheduled arrivals не применяется. Rate0 — finite unpaced burst.
Elapsed/rates включают финальный drain. Oracle/reporting исключены из measured interval.
Latency histograms120s/3significant digits; CSVμs, counters/durations raw с units.

| Series002 | Trials | Конфигурация | Артефакты |
|---|---:|---|---|
| Capacity | 180 | W1/W2/W3 ×10K/50K/100K/unpaced ×3modes ×5trials | [12таблиц](comparison.md), [CSV](windows-capacity-002/summary.csv), [ranges](windows-capacity-002/tables.md) |
| Operational | 120 | W2/W3, те же rates/modes/trials, bucket5/10 | [tables](windows-operational-002/tables.md), [CSV](windows-operational-002/summary.csv) |
| Minimal probes | 45 | W1/W2/W3 ×3modes ×5trials, unpaced | [tables](windows-minimal-002/tables.md), [CSV](windows-minimal-002/summary.csv) |
| Slow consumer | 15 | W3,512/32events,capacity2,delay1ms/request | [CSV](windows-overload-002/summary.csv) |
| IPC window | 5 | W3/Aeron,16384/32events,delay1ms | [CSV](windows-aeron-overload-002/summary.csv) |
| JFR | 2 | W3 DIRECT/IPC,2048/256events,profile+GC logs | [CSV](windows-diagnostic-002/summary.csv), [recordings](windows-diagnostic-002) |

Все367финальных E2E runs: correctness PASS, outstanding0/gateway queue0 после drain.
После каждого: exact authoritative/reconstructed L3/FIFO/L2, quantities/own lifecycle,
journal replay, risk commitments и independent BigInteger position/cash/MTM.
W1 проверяет book через независимое воспроизведение своей deterministic trace.
Linux: system build PASS; общий build FAIL из-за3старых lab timeouts.17valid trials и1invalid
IPC run (ConductorServiceTimeout≈11,3s, затем14outstanding) сохранены отдельно:
[logs/XML](linux-verification), [raw](linux-capacity-001).14outstanding не означают14доказанных
lost orders. В002Linux данные не участвуют; timeouts/JVM flags не повышались для сокрытия ошибки.

## Unpaced capacity: основная таблица

Median пяти trials. Source/s — consumed source events; C/F/D — sent order commands / unique
own fills / dropped external events за один run. `ordersSent`/`ordersCompleted` считают
New/Cancel/Replace commands, не число уникальных orders/trades. W2 содержит только New.
Latency: W1=decision; W2/W3=fullCycle до command response/Ack/Fill/Cancel accounting,
**не time-to-fill пассивной заявки**. p50/p99/p99.9 — μs.
Allocation denominator — **offered source events** (включая dropped attempts), сумма двух
business owners. Aeron infrastructure agents не входят в owner deltas.

| Workload | Mode | Source/s | C/F/D | p50 | p99 | p99.9 | B/offered source |
|---|---|---:|---:|---:|---:|---:|---:|
| W1 | DIRECT | 48011.78 | 0/0/0 | 12.81 | 100.93 | 299.52 | 15560 |
| W1 | SPSC | 27803.95 | 0/0/0 | 23.90 | 152.70 | 306.69 | 15515 |
| W1 | AERON_IPC | 35579.15 | 0/0/0 | 19.50 | 115.26 | 302.59 | 15387 |
| W2 | DIRECT | 399.03 | 2048/2048/0 | 1856.51 | 9076.74 | 11919.36 | 4402452 |
| W2 | SPSC | 439.75 | 2048/2048/0 | 2059.26 | 8683.52 | 12345.34 | 4400655 |
| W2 | AERON_IPC | 412.78 | 2048/2048/0 | 2557.95 | 10944.51 | 12910.59 | 4256650 |
| W3 | DIRECT | 80.35 | 4096/2048/0 | 10346.50 | 36536.32 | 50626.56 | 14655598 |
| W3 | SPSC | 9891.09 | 4/20/379 | 68222.98 | 90374.14 | 90374.14 | 152863 |
| W3 | AERON_IPC | 4908.71 | 154/671/0 | 4227.07 | 28098.56 | 28590.08 | 287866 |

У всех60W2capacity trials2048accepted commands и один checksum
`19e3e9aeea65523f7125e154a01ca1c6c7a006c842764310cf77afc3a1500f2b`.
Это SHA-256 binary `BenchmarkWire.authority` v1 (book/own orders/executions, включая warmup),
отдельный format от domain book checksum/SimulationSnapshot canonical v1.
Median rates различаются, ranges см. comparison.md; устойчивое универсальное превосходство
архитектуры по пяти finite-history runs не установлено.

W3 различается объёмом принятой trading work: DIRECT4096commands против SPSC median
4, IPC154.
Pending quote/cancel slots удерживаются до Ack; external backlog/FIFO/refusals меняют
возможности обновить quotes. Нельзя объявлять ratio source throughput ускорением одинаковой
работы. W3 source driver посылает external instructions через тот же transport, и ingress
включает генерацию exchange publications. Это конкретная lab orchestration, а не отдельный
независимый production feed publisher.

W1 timed path не использует transport: matching/Aeron owners idle и могут конкурировать
за CPU; его строки не измеряют handoff. Для переноса отдельно добавлен echo microbenchmark.

## Где накапливается задержка

10K offered/s уже выше measured finite-history capacity W2 и DIRECT W3. Названия Low/Medium/High
не означают ненасыщенный режим этих компонентов. DIRECT может иметь малый outstanding,
но отставать от заранее запланированного source schedule.
W2/10K: независимые median p99 соответствующих интервалов, **milliseconds**:

| Mode | Ingress p99 | FullCycle t1→t6 p99 | ScheduledFullCycle t0→t6 p99 |
|---|---:|---:|---:|
| DIRECT | 4689.23 | 10.26 | 4693.43 |
| SPSC | 4630.51 | 10.28 | 4634.71 |
| AERON_IPC | 4664.07 | 11.34 | 4668.26 |

Percentiles разных интервалов не складываются. FullCycle без ingress не описывает всю
задержку с planned arrival. requestQueue доступен внутри одной JVM; IPC one-way time не
вычисляется из разных nanoTime origins. transportRoundTrip — residual RTT минус server-local
processing duration, содержит polling/codec и работу до poll, не чистый primitive offer cost.

## Backpressure и operational profile

Unpaced operational W2/DIRECT median: 3sent commands/fills,
2015rejected,30LocalNotSent из2048source events;
gateway high-water32, final queue0. Начальный burst5tokens уже
участвовал в warmup; bucket между фазами не сбрасывается. Высокий consumed throughput
в operational profile отражает обработку отказов, а не такую скорость orders.

Capacity W3/SPSC: median dropped379, observed queue high-water
1024. Controlled capacity2/slow consumer512events: median
3consumed/509dropped,
2sent/3fills. Full drain проверен.

IPC burst16384: consumed8150..8153, dropped8231..8234, unsuccessful offers
9444..9642, max outstanding8126..8134, final outstanding0,5/5correctness PASS.
`fullAttempts` для IPC объединяет non-success returns, включая administrative/not-connected,
и попытки own commands; это не точный счётчик исключительно BACK_PRESSURED. Gateway
LocalNotSent учитывает известные до отправки отказы. Event occupancy IPC не собрана;
outstanding является end-to-end backlog. SPSC high-water sampled и может пропустить пик.

## Observer effects

W2/unpaced, source events/s, median[min..max], одинаковый accepted trace:

| Mode | Detailed probes | Minimal probes |
|---|---:|---:|
| DIRECT | 399.03 [355.19..476.58] | 405.34 [365.42..448.95] |
| SPSC | 439.75 [392.91..482.74] | 441.28 [428.93..489.90] |
| AERON_IPC | 412.78 [350.53..451.12] | 406.92 [396.83..434.15] |

Серии on/off запускались последовательно, не interleaved; warmup/host scheduling остаются
confounders. Это observed differences, не точная изолированная стоимость timer/histogram.
Minimal mode сохраняет correlation/counters/status queries, выключает hist samples/t3 callback.
**Его p99 observer effect не измерен**. В asynchronous W3 ещё и меняются command sets.

Отдельный DIRECT JFR run: 4096commands/2048fills,
72.60source/s, fullCycle p9938141.95μs.
Сравнивать с baseline ranges; один diagnostic run не изолирует причинный overhead.
IPC diagnostic: 126commands/596fills, другой объём работы,
поэтому throughput ratio с capacity baseline не является чистым JFR overhead.

## Allocations и GC

DIRECT JFR sample stacks, первые business frames:

- `org/hft/risk/PreTradeRiskManager.lambda$snapshot$3:331`: sampled weight≈9.91GB;
- `org/hft/risk/RiskSnapshot.<init>:33`: sampled weight≈3.49GB;
- `org/hft/orders/OrderLifecycleTracker.copy:43`: sampled weight≈2.50GB;
- `org/hft/gateway/GatewayControl.lambda$status$2:199`: sampled weight≈2.06GB;

Это свидетельство аллокаций growing risk/status snapshots и lifecycle/journal copies,
а не доказательство «records медленные». В IPC exchange первые sites — MatchingEngine.State.copy.
Status queries выполняются и orchestration, и harness counters/drain; их стоимость включена.
Exact measured-phase B/offered event получены owner counters. JFR sample weights statistical;
recording охватывает startup/warmup и untimed final oracle/reporting, а не только hot path.

Whole-recording `GCPhasePause` events, units ms:

| Recording | Events | Sum duration | Max duration |
|---|---:|---:|---:|
| IPC exchange | 4 | 9.320 | 2.929 |
| IPC client | 4 | 8.897 | 3.654 |
| DIRECT | 195 | 266.114 | 2.699 |

MXBean `gcCollectionMillis` в summary — collection time, не точная STW pause sum.
Causal correlation конкретного p99 sample с GC не установлена.
[DIRECT stacks](windows-diagnostic-002/W3-0-CAPACITY-true-DIRECT-0/profile.jfr.analysis-depth64.json),
[IPC client](windows-diagnostic-002/W3-0-CAPACITY-true-AERON_IPC-0/profile.jfr.analysis-depth64.json),
[IPC exchange](windows-diagnostic-002/W3-0-CAPACITY-true-AERON_IPC-0/exchange-profile.jfr.analysis-depth64.json).
Expanded event JSON сохранён локально и исключён из Git как воспроизводимый большой view;
.jfr и analysis summaries сохранены. Восстановление: `jfr print --json --stack-depth 64
--events jdk.GCPhasePause,jdk.ObjectAllocationSample FILE`.

## Component JMH и isolated handoff

JMH1.37;3forks,3×1s warmup,5×1s measurement/fork,AverageTime,-prof gc.
Mean±JMH error, ns/op. [Raw domain JSON](jmh-results-002.json), [log](jmh-002.log).

| Benchmark | ns/op | GC profiler B/op |
|---|---:|---:|
| matching FIFO | 1429.73±36.26 | 13330.69* |
| matching PRO_RATA | 1577.11±45.57 | 14130.69* |
| orderBookApply | 101.31±2.53 | 432.00 |
| riskReservation | 1100.94±20.93 | 7712.01* |
| strategyEvaluation | 17.85±0.11 | 120.00 |

*Risk/matching B/op включают invocation setup fixtures: это **не reserve-only/match-only
allocations**. Fixture creation исключена из timed method, но учитывается GC profiler.
Matching fixture: один level,2resting orders20/30shares,incoming10; allocation policies
сравниваются отдельно от transport architecture. E2E сохраняетFIFO.

Isolated 8-byte sequence echo, one request in flight, без book/strategy/risk/matching.
SPSC использует две queues и один token с explicit ownership lease; IPC — binary8B в
каждую сторону, driver SHARED/1MiB, отдельный echo JVM. Sequence validation1000RTT для
обоих channels прошла до измерений. Результат возвращается JMH, работа не заменена constant.
[Raw handoff JSON](jmh-handoff-002.json), [sources](handoff-sources).

| Channel | Round-trip ns/op, mean±error |
|---|---:|
| SPSC | 445.13±36.69 |
| AERON_IPC | 268.43±4.65 |

Это closed-loop transport control, не W3 и не overload percentiles. Payload representation,
layout/lease и CPU placement отличаются; ранжирование этого8Bcase нельзя переносить на
полный pipeline с DTO codec/business state. RTT измеряется целиком caller JVM/JMH;
сырые timestamps разных JVM не вычитаются. Handoff GC profiler относится к caller JVM
(включая его agents), exchange JVM allocations туда не входят.

## Ограничения и Stage6

Growing histories делают стоимость/state нестационарными. Warmup256 не доказывает завершение
JIT tiering.2048source observations дают лишь≈2наблюдения за границей p99.9; W3 command
samples могут быть единицами, и его p99.9 близок к max крошечной выборки. Нельзя обещать
steady-state/production tail latency или throughput targets по этим finite traces.
Ненасыщенный order-path baseline потребует меньших offered rates, а долгий steady state —
отдельно согласованной модели history lifetime. Stage6 оставлен открытым; оптимизация
business state, дополнительные исследования и переход дальше требуют отдельного согласия.
