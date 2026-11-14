# Exploratory series001: host CPU contention

После выполнения обнаружен зависший собственный sandbox Gradle java-version probe (PID14924),
потреблявший примерно1logical CPU. Он остановлен перед серией002; delta остальных Java
processes в2-second preflight=0. Все performance числа ниже относятся к **contended series001**
и не являются финальным unloaded comparison. Correctness results остаются действительными.
Raw/source artifacts001 сохранены без изменений. Основной report обновляется по series002.

# LLT-024.2 — finite-history pipeline measurements

Date:12ноября2026. Base Git revision:`ea3602095aa6f4d09210a3d28e41b17229e1ec72` +
изменения Codex; точные source snapshots и SHA256 лежат в каждой series.
[Методика и точные timestamp boundaries](../performance/README.md).
[Linux VM connection](../../../environment/linux-vm.md).

Hypotheses: DIRECT может уменьшать стоимость handoff; SPSC добавляет parallel execution;
IPC добавляет codec/межпроцессную передачу и process isolation. Growing baseline state
может доминировать над transport cost. Это проверяемые гипотезы без latency targets.
Изменений representation, GC tuning и оптимизации business logic не было.

## Correctness

Windows full clean build:690test executions, failures/errors/skipped0; R1–R4 replay/oracles
и canonical hashes совпали с предыдущей системой. [Windows verification](../performance/verification).
Семь новых JUnit tests покрывают bounded SPSC wrap/full/FIFO и100000thread handoffs,
неизменное arrival schedule, W1/W2/W3×3transports, malformed/truncated wire,
DEFINITELY_NOT_SENT, equality одинаковой принятой W2trace между transport modes,
operational queue expiration и sent/rejected/notSent accounting.

После каждого успешного measured trial: exact reconstructed/authoritative L3/FIFO/L2,
quantities/own lifecycle, journal replay, risk commitments, independent BigInteger
position/cash/MTM, уникальные fills, отсутствие unknown/reserved outcomes,
gateway queue0 и outstanding0. W1 проверяется независимым book replay той же trace.

Linux system build PASS; общий build FAIL: три historical lab timeouts.
[Logs](linux-verification). Linux performance серия остановлена на первом invalid IPC run;
17успешных finite traces сохранены отдельно. [Подробности](../performance/analysis.md).

## Что считается измерением

FIFO; seed2402; capacity1024; initial256warmup source events в тех же JVM, затем полный drain
перед measurement2048events. Growing histories сохраняются. Target offered rates10K/50K/100K/s
и unpaced0. По5fresh trading JVMs на основное сочетание, IPC запускает ещё exchange JVM.
В каждом run выводятся exact command/JVM args, heap, collector names и counters;
environment.json/lscpu либо Windows platform metadata сохраняются рядом.
No affinity; application busy-spin; Aeron SHARED driver, default idle strategy.
Старт server/seed/warmup/oracle/report не входят в elapsed measurement.
Rates denominator — elapsed с drain; source scheduled debt остаётся в latency.

HdrHistogram120s/3digits; raw nanoseconds → CSV microseconds. Нет CO correction поверх
реальных planned timestamps. fullCycle/RTT — completion команды (Ack/Fill/Cancel response),
не time-to-fill пассивной заявки. W1 не посылает orders и не измеряет transport handoff.
IPC one-way queue wait/event occupancy недоступны; n/a явно отделено от measured0.

Alloc/event — сумма двух business owners/source event, DIRECT включает обе функции
в одном owner. MediaDriver/client conductor allocations отдельно не включены.
Сравнивать также sent/completed/fills: отказавший workload выполняет меньше business work.
GC collection millis — MXBean collection time; STW pauses требуют JFR/GC diagnostic series.
Raw `ordersSent`/`ordersCompleted` и таблицы Orders sent/s означают **order commands**
(New/Cancel/Replace). Unique own orders и fills — иные знаменатели; W2 использует только New.

## Raw series

Windows11 build26200, Intel Core i5-13600KF,14cores/20logical CPUs; Corretto21.0.4+7,
G1, Xms256MiB/Xmx768MiB, без affinity. [CPU inventory](windows-cpu.json),
[полные environment/JVM flags](windows-capacity-001/environment.json).
VirtualBox VM оставалась запущенной; после Linux failures guest benchmark/tests были завершены.
Hybrid host scheduling, JIT warmup и шум окружения не контролировались как на bare metal стенде.

| Series | Trials | Configuration | Артефакты |
|---|---:|---|---|
| Capacity | 180 | W1/W2/W3 ×10K/50K/100K/unpaced ×3modes ×5trials;2048events/256warmup | [12 отдельных таблиц](comparison.md), [raw CSV](windows-capacity-001/summary.csv), [ranges](windows-capacity-001/tables.md) |
| Operational | 120 | W2/W3, те же rates/modes/trials/count; bucket5/10 | [таблицы](windows-operational-001/tables.md), [CSV](windows-operational-001/summary.csv) |
| Minimal probes | 45 | W1/W2/W3 ×3modes ×5trials, unpaced;2048/256 | [таблицы](windows-minimal-001/tables.md), [CSV](windows-minimal-001/summary.csv) |
| Slow consumer | 15 | W3 ×3modes ×5trials, unpaced,512/32, capacity2, delay1ms/request | [таблицы](windows-overload-001/tables.md), [CSV](windows-overload-001/summary.csv) |
| IPC publication window | 5 | W3/Aeron, unpaced,16384/32, delay1ms | [CSV](windows-aeron-overload-001/summary.csv) |
| JFR diagnostics | 2 | W3 DIRECT/IPC, unpaced,2048/256, profile+GC logs | [CSV](windows-diagnostic-001/summary.csv), [recordings](windows-diagnostic-001) |

Все367Windows E2E trials: correctness PASS, post-drain outstanding0/gateway queue0.
Linux17valid+1invalid находятся в отдельной серии и не агрегируются с Windows.
Operational W1 не повторяется: этот workload не использует gateway и не создаёт commands.
Каждая серия хранит exact commands/exit/stdout, sources+SHA256 и raw histograms.
Failed Linux run сохранён и не включён в comparative distribution.

## Основное сравнение: unpaced, capacity, detailed probes

Median пяти trials. Throughput — consumed source events/s; p50/p99/p99.9 — microseconds.
Latency: W1 decision, W2/W3 fullCycle. Allocations — business owners B/source event.
Число C/F/D за один run — median sent order commands / fills / dropped external events.

| Workload | Mode | Source/s | C/F/D | p50 | p99 | p99.9 | B/source event |
|---|---|---:|---:|---:|---:|---:|---:|
| W1 | DIRECT | 39621 | 0/0/0 | 16.10 | 108.61 | 376.32 | 15566 |
| W1 | SPSC | 29537 | 0/0/0 | 20.91 | 127.36 | 358.40 | 15497 |
| W1 | IPC | 28217 | 0/0/0 | 22.02 | 136.06 | 257.79 | 15452 |
| W2 | DIRECT | 447.95 | 2048/2048/0 | 1745.92 | 7028.74 | 10936.32 | 4402450 |
| W2 | SPSC | 446.79 | 2048/2048/0 | 2058.24 | 8503.30 | 10231.81 | 4403283 |
| W2 | IPC | 417.44 | 2048/2048/0 | 2551.81 | 10625.02 | 12918.78 | 4256395 |
| W3 | DIRECT | 123.14 | 4096/2048/0 | 6639.62 | 21413.89 | 32374.78 | 14655552 |
| W3 | SPSC | 10854.90 | 4/20/368 | 63373.31 | 90505.22 | 90505.22 | 144324 |
| W3 | IPC | 4447.27 | 144/688/0 | 5115.90 | 17219.58 | 20545.54 | 274909 |

W1 не передаёт сообщения transport в timed path: idle matching owner/Aeron agents и scheduler
могут влиять на конкуренцию за CPU, но это **не измерение SPSC/Aeron handoff cost**.

У всех60W2capacity trials ровно2048accepted commands и один authority checksum
`19e3e9aeea65523f7125e154a01ca1c6c7a006c842764310cf77afc3a1500f2b`.
Это наиболее сопоставимая часть опыта. SPSC не показывает устойчивого выигрыша throughput
над DIRECT на этих traces; IPC имеет больший median fullCycle. Диапазоны см. comparison.md;
не выводить статистическую универсальность из пяти finite runs.

W3 показывает изменение feedback/backpressure, а не ускорение равного объёма торговой работы:
DIRECT создаёт4096commands, SPSC median4, IPC144. Не объявлять ratio10855/123 ускорением
торгового pipeline. Pending quote/cancel ownership, FIFO external backlog и queue refusal
меняют число возможностей обновить котировки при тех же правилах стратегии.
Для SPSC W3 fullCycle histogram median имеет только4samples; его p99.9 практически max
этой крошечной выборки. IPC fullCycle samples также существенно меньше source count.

## Backpressure и operational limits

Unpaced operational W2 median:3sent/fills,2015rejected,30LocalNotSent из2048source events;
gateway high-water32, final queue0. Начальный burst5tokens уже участвовал в warmup;
bucket между фазами не сбрасывался. Consumed≈7,5–7,9K/s означает быструю обработку
**отказов**, а не столько отправленных orders.

Unpaced capacity W3/SPSC: max observed queue1024, median dropped368,
max outstanding1026. После drain нет потерянных accepted commands.
Controlled slow-consumer/capacity2,512events: SPSC median509dropped,3consumed,
2sent commands/3fills; DIRECT выполняет512fills/1024commands. IPC для512events
не заполняет своё значительно большее окно и в основном накапливает backlog.

Поэтому отдельно выполнен IPC burst16384: во всех5runs8153consumed +8231dropped,
4sent commands/20fills, max outstanding8105..8121, unsuccessful offers9209..9273,
elapsed10,57..12,61s, final outstanding0 и correctness PASS. Часть unsuccessful offers
относится к собственным попыткам отправки, отражённым через LocalNotSent; это не только
dropped external events. Return-code categories не разделены: счётчик нельзя назвать
точным количеством исключительно BACK_PRESSURED. IPC event occupancy/one-way queue time
не измеряются; outstanding — end-to-end backlog, а не физический queue counter.

## Instrumentation и diagnostics

Unpaced W2 throughput median [min..max], events/s, при одинаковом accepted trace:

| Mode | Detailed probes | Minimal probes |
|---|---:|---:|
| DIRECT | 447.95 [427.67..490.27] | 484.48 [465.69..504.62] |
| SPSC | 446.79 [405.68..549.62] | 494.73 [487.72..531.82] |
| IPC | 417.44 [364.12..534.60] | 533.29 [465.93..544.10] |

Различие медиан заметно, но ranges пересекаются; probes on/off запускались отдельными
сериями, warmup ограничен и CPU affinity отсутствует. Это свидетельство observer/environment
effects, не точная изолированная стоимость timer/histogram. Minimal mode сохраняет counters,
correlation и status queries, отключает detailed histograms/t3 callback. **p99 observer effect
этим minimal run не измерен**, поскольку samples в нём выключены. В W3 asynchronous modes
ещё и отличаются accepted command sets: их throughput ratio не является оценкой probe cost.

Отдельный DIRECT JFR run:4096commands/2048fills,121,26source/s, fullCycle p99≈21479μs,
против baseline median21414μs; одиночный diagnostic run находится внутри baseline variability.
IPC diagnostic создал только52commands/260fills, поэтому сравнение его throughput с baseline
не изолирует JFR overhead. Оба recording families находятся отдельно от baseline tables.

Allocation sample stacks в DIRECT чаще всего указывают на:

- `PreTradeRiskManager.lambda$snapshot$3:331`: sampled weight≈9,75GB;
- `RiskSnapshot.<init>:33`:≈4,26GB;
- `GatewayControl.lambda$status$2:199`:≈2,52GB;
- `OrderLifecycleTracker.copy:42–43`:≈3,23GB суммарно.

В IPC exchange recording первые sites — `MatchingEngine$State.copy:40–41`.
Это подтверждает, что growing snapshots/history copies реально выделяют память;
точные **measured-phase** bytes получены отдельными owner counters. JFR weights sampled,
recording включает startup/warmup/final oracle; не выдавать weights за точное распределение
только hot path. Status queries выполняются как реальной strategy/gateway orchestration,
так и counters/drain harness: наблюдение состояния тоже входит в измеренную стоимость.

DIRECT recording:194`GCPhasePause` events, суммарно217,63ms, max15,89ms.
IPC client:3events/max3,72ms; exchange:4events/max2,80ms.
Это whole-recording events, не паузы исключительно timed interval. Exact causal correlation
конкретного p99 sample с GC не установлена. Raw GC logs/JFR позволяют продолжить анализ;
латентность отражает также service work и накопленный scheduled/queue delay.
[Полные DIRECT stacks](windows-diagnostic-001/W3-0-CAPACITY-true-DIRECT-0/profile.jfr.analysis-depth64.json),
[IPC client](windows-diagnostic-001/W3-0-CAPACITY-true-AERON_IPC-0/profile.jfr.analysis-depth64.json),
[IPC exchange](windows-diagnostic-001/W3-0-CAPACITY-true-AERON_IPC-0/exchange-profile.jfr.analysis-depth64.json).
Expanded event JSON (включая depth64) создан локально, но исключён из Git как воспроизводимый
view большого размера. Исходные .jfr, summaries и analysis JSON сохранены; exact command
`jfr print --json --stack-depth 64 --events jdk.GCPhasePause,jdk.ObjectAllocationSample FILE`
восстанавливает этот view. Исходные recordings/source snapshots не переписывались.

## Component JMH

JMH1.37,3forks,3×1s warmup,5×1s measurement/fork,-prof gc; average time,
ns/op, mean±JMH error. [Raw JSON](jmh-results.json), [stdout](jmh.log).

| Benchmark | ns/op | GC profiler B/op |
|---|---:|---:|
| orderBookApply (normalized per Replace) | 51.77±2.05 | 432 |
| strategyEvaluation | 10.46±0.78 | 120 |
| riskReservation | 646.03±33.89 | 7712* |
| matching FIFO | 821.88±59.02 | 13197* |
| matching PRO_RATA | 943.22±43.23 | 14235* |

*Risk/matching allocation counts включают invocation setup fixtures; **это не чистые
reserve-only/match-only B/op**. Fixture creation вне timed method, но внутри GC profiler
accounting. Matching fixture — один price level с2resting orders20/30shares и incoming10;
это отдельное сравнение allocation policies, не transport modes. E2E baseline сохраняетFIFO.
Micro strategy10ns не означает E2E10ns: L2, snapshots, lifecycle/risk, exchange и handoff
не входят в этот чистый evaluate benchmark. JMH не даёт p99.9 pipeline.

## Практические пределы

2048source observations дают≈2наблюдения за границей p99.9; command samples могут быть
ещё меньше. Warmup256 не доказывает завершение tiered compilation. Это характеристика
конечной trace и history growth, не доказанный steady-state production latency baseline.
Нет оснований закрывать Stage6 или обещать production throughput по этим данным.
Следующий этап/оптимизация baseline отдельно согласуются с пользователем.
