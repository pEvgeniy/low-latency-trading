# Шаг 2: один business snapshot в gateway admission

13 ноября 2026. По согласованному запросу Codex профилировал W2/DIRECT,
заменил один snapshot caller и проверил тот же сценарий на 2048 measured events.
Первый шаг telemetry уже включён в обе стороны A/B. Архивные серии не изменялись.

## Гипотеза и выбранное изменение

При `GatewayControl.admission()` выражение `risk.snapshot().killSwitch()`
копирует portfolio и историю reservations ради boolean. В диагностической JFR
это самый дорогой caller полного risk snapshot: sampled weight 1 695 709 288 B.
Все risk snapshots inclusive: 3 426 025 400 из 8 701 232 536 B sampled weight.
Это статистические оценки всей recording с warmup/oracle, не точный measured-phase
accounting. [До](profile-before-analysis.json), [после](profile-after-analysis.json).
JFR после изменения больше не содержит выбранный snapshot caller.

Добавлен O(1) synchronized getter `PreTradeRiskManager.killSwitch()` и заменено
только чтение внутри admission. Конструктор gateway, readiness/reconciliation checks,
pump, QuoteManager, matching, histories и snapshot API сохранены. Новый getter
возвращает тот же флаг без allocations и изменения состояния. Gateway уже держит
тот же risk monitor: reentrant synchronized read сохраняет прежнюю атомарность
check/reserve/dispatch и happens-before, нового lock order нет.

Критерий принятия: меньше owner B/event во всех парах, одинаковый authority checksum,
correctness tests и replay PASS. Если состояние расходится или allocations стабильно
не уменьшаются, гипотеза отклоняется. Для времени — отдельный наблюдаемый результат,
без заданной цели и без заявления о steady-state latency.

## Валидация

`:trading-system:build :trading-system:preparePerformance :trading-system:simulationDemo`
— PASS: 52 test executions, failures/errors/skipped 0, verifyIsolation PASS.
Новый `RiskGateObservationTest` держит gateway ACTIVE и включает именно risk flag:
New отвергается с HALTED без dispatch/reservation; Cancel остаётся доступным;
после выключения flag New отправляется. Чтения равны snapshot и не меняют state/journal.
Существующие сценарии recovery, queue и lifecycle прошли в system suites.

R1–R4 exact replay/oracles PASS, SHA-256 прежние:

| Сценарий | SHA-256 |
|---|---|
| R1 | `3646ef47a98967f2ca5c87a195fb172a5a7f18bbab20372e9d89c02efd614038` |
| R2 | `4bab2c8ffd2152831378831168f436a99a26f903115b5b6036a13c4c2c53236e` |
| R3 | `3f67c6dbca41083aed5f687910fb5379571cdd4e3f3ca004263a51957c996dca` |
| R4 | `3528fca968cf35d65097972e865892211fd48e857e93d440364435248f6053ad` |

[Лог](validation.log), [test summary](validation-summary.json).

## Парный опыт

Windows 11, Corretto 21.0.4+7-LTS, DIRECT/W2/CAPACITY/FIFO, seed2402,
2048 measured + 256 unpaced warmup events, probes=true, scalar telemetry,
capacity1024, `-Xms256m -Xmx768m`. Все trial commands сохранены.
На каждый trial отдельная JVM. Три пары для rate0, затем три пары для rate10000;
внутри каждой группы порядок before/after, after/before, before/after.
Tests и JFR не выполнялись одновременно с A/B. Preflight за 2s не обнаружил
CPU activity у существующих Java processes; это не исключает прочий OS noise.
JFR trials вынесены отдельно и в таблицу ниже не входят.

Таблица показывает медианы трёх trials каждого варианта, а не объединённые percentiles.

| Метрика | Unpaced до | Unpaced после | 10 000/s до | 10 000/s после |
|---|---:|---:|---:|---:|
| Вся пачка, ms | 4457,94 | 3895,10 | 3672,68 | 3444,59 |
| Owner B/source event | 4 166 314 | 3 811 901 | 4 166 092 | 3 811 908 |
| p99 ingress, ms | 4341,10 | 3783,26 | 3412,07 | 3187,67 |
| p99 scheduledFullCycle, ms | 4345,30 | 3787,46 | 3414,16 | 3189,77 |
| p99 fullCycle, ms | 6,90 | 5,68 | 5,74 | 4,87 |
| GC count | 54 | 50 | 54 | 50 |

Owner allocations уменьшились на 8,50–8,51% во всех шести парах.
Elapsed time уменьшился в каждой паре: 11,46–14,22% unpaced и 6,09–13,11%
при rate10000. Это локальное улучшение данного finite-trace опыта; три пары
не дают универсальной оценки ускорения. Между rate0 и rate10000 выводов об
эффекте темпа не делаем: группы запускались последовательно.

Все 12 trials: correctness PASS, 2048 sent/completed/fills; outstanding, gateway queue,
rejected, notSent, droppedExternal = 0. Authority checksum совпал между trials и
с исторической серией W2 на той же trace:
`19e3e9aeea65523f7125e154a01ca1c6c7a006c842764310cf77afc3a1500f2b`.
Проверены SHA-256 661 entries frozen artifacts и 12 authority binary files.

Критерий принят. Прежняя проблема не устранена: при rate10000 входное расписание
длится около 0,205s, обработка после изменения — 3,30–3,45s. Поэтому schedule lag
всё ещё достигает секунд, хотя собственный t1→t6 fullCycle имеет p99 около 5ms.
В unpaced режиме все due times равны старту: ingress там показывает положение
внутри пачки, а не отставание от внешнего arrival rate.

256 warmup не доказывают steady state; histories продолжают расти, стоимость зависит
от длины trace. Поэтому B/event здесь около 3,8MB, а не около 1MB в опыте на512 events.
p99.9 при2048 samples имеет около двух tail observations и не используется для вывода.
Исторические 4–6s не являются A/B-контролем этого шага: baseline здесь уже со scalar
telemetry, и условия host могли измениться. Сравниваем только frozen before/after.

## Артефакты и повторение

- [12 результатов](summary.csv), [парные изменения/medians](comparison.json), [лог](run.log).
- [Raw и отдельные JFR trials](raw), [Java preflight](java-preflight.json).
- Frozen compiled variants/source snapshots: [before](before), [after](after), каждый со своим sha256 manifest.
- [Runner](../snapshot-step2/run.py), [JFR analysis](../snapshot-step2/analyze.py), [summary/verification](../snapshot-step2/summarize.py).

Собрать baseline, выполнить `run.py capture --variant before --output <новый-каталог>`,
сделать изменение и повторить build/tests, затем capture с `--variant after`.
`run.py profile --variant before|after --output <каталог>` запускается отдельно;
`run.py compare --output <каталог>` исполняет 12 A/B trials. Все команды — из корня
репозитория; existing variants/trials не перезаписываются. JFR export:

```text
jfr print --json --stack-depth 128 --events jdk.ObjectAllocationSample <profile.jfr>
python docs/experiments/trading-system/snapshot-step2/analyze.py <allocations.json>
python docs/experiments/trading-system/snapshot-step2/summarize.py <каталог>
```

Сохранять `--stack-depth 128` важно и при записи (`FlightRecorderOptions=stackdepth=128`),
и при export: default print depth скрывает caller frames. Sampled weights не подменяют
точные measured-phase owner allocation counters.

Следующий кандидат по контрольному profile — полные snapshots ради reconciliation
в pump/admission. Это наблюдение для следующего согласованного шага; код там не изменён.
