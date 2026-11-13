# Шаг 3: readiness/reconciliation checks без полного risk snapshot

13 ноября 2026. Реализация Codex по согласованному запросу пользователя.
Убрано копирование portfolio/reservations из проверок gateway; правила gates сохранены.
Архивные результаты и snapshots не менялись.

## Изменение и критерий

Гипотеза: полные `risk.snapshot()` в admission/pump/onEvent нужны только ради
readiness/reconciliation flags. Narrow reads уменьшат allocations и стоимость события.
Критерий принятия: correctness и replay PASS, одинаковое итоговое состояние во всех
trials, allocations ниже во всех шести A/B-парах. Влияние на время проверяется отдельно.

Добавлены synchronized `PreTradeRiskManager.tradingReady()` и
`reconciliationRequired()`. Второй вызывает тот же private predicate, что snapshot.
Gateway использует их в admission, pump, onEvent, reset, constructor и status;
constructor/status также читают существующий scalar killSwitch getter.
`GatewayStatus` сохраняет прежние поля и detached cancel attempts.
Full risk snapshot API и его остальные callers сохранены.

Каждый составной gateway check по-прежнему держит существующий risk monitor.
Новые getters reentrant: unlock/check/send разрыва нет, видимость задаётся прежним
happens-before. Несколько отдельных вызовов извне под разными lock acquisitions
не являются атомарным snapshot.

Readiness read — O(1), без allocations. Reconciliation read остаётся O(n) с временным
tracker view/list copy и scan: private predicate не изменён. Этот шаг убирает только
полные accounting/reservation maps, не объявляет все gates O(1) или allocation-free.
Поведение reconciliation, risk, matching, tracker transactions и journal не переписано.

## Валидация

System build/preparePerformance/simulationDemo PASS: 58 test executions,
failures/errors/skipped 0, verifyIsolation PASS. R1–R4 exact replay/oracles PASS;
все четыре SHA-256 совпали с предыдущим шагом (значения в validation-final.log).
В финальном запуске 5 Gradle tasks UP-TO-DATE; test и testPerformance XML суммированы
в validation-summary.json, новые performance tests исполнены.

Шесть новых executions проверяют:

- readiness=false отвергает New с NOT_READY без reservation/dispatch; восстановление разрешает New;
- disconnect, halt, UNKNOWN send и inconsistent update сохраняют reconciliation gate;
- getters/status совпадают с полным snapshot, не меняют risk/journal/queue и не dispatch команды;
- reconnect/reconcile не включают trading автоматически; reset требует readiness и explicit authorization.

[Итоговый лог](validation-final.log), [test summary](validation-summary.json).
Первый compile нового test обнаружил неверное имя accessor `connected()`;
исправлено на `transportConnected()`, исходный failed log сохранён как validation.log.

## Тот же ограниченный A/B

Baseline — завершённый шаг2. Frozen before classes/sources сверены по hashes с его
verified after (кроме classpath.txt с новыми абсолютными путями).
Общий [runner](../snapshot-step2/run.py) не менялся: DIRECT/W2/CAPACITY/FIFO,
seed2402,2048 measured+256warmup,probes=true,scalar telemetry,capacity1024.
Windows11,Corretto21.0.4+7-LTS,heap256–768MiB. Fresh JVM на trial.
Три пары unpaced, затем три пары rate10000; в каждой группе A/B,B/A,A/B.
Tests закончены до trials, параллельных JFR/tests не было. Java CPU preflight за2s
не обнаружил activity; прочий host noise не исключён.

Медианы трёх trials каждого варианта; percentiles между trials не объединялись:

| Метрика | Unpaced до | Unpaced после | 10 000 событий/с до | После |
|---|---:|---:|---:|---:|
| Время всей пачки, ms | 3514,66 | 1993,87 | 3432,62 | 2019,86 |
| Время пачки / 2048, ms/event | 1,716 | 0,974 | 1,676 | 0,986 |
| Owner allocated B/event | 3 811 927 | 2 490 111 | 3 811 662 | 2 490 150 |
| p99 fullCycle, ms | 5,08 | 2,51 | 4,95 | 2,51 |
| p99 ingress, ms | 3443,52 | 1962,93 | 3170,89 | 1786,77 |
| p99 scheduledFullCycle, ms | 3445,62 | 1965,03 | 3175,09 | 1787,82 |
| GC count | 50 | 32 | 50 | 32 |

Средняя стоимость здесь — measured elapsed (включая drain) / source event count,
а не среднее из fullCycle histogram. 10 000/s — заданный темп, количество событий2048.
При этом темпе тест планирует подавать событие каждые100µs, всю пачку примерно за0,205s.
Тот же thread подаёт и обрабатывает события, поэтому ingress показывает опоздание подачи
относительно due time, а не время в реальной независимой входной queue.
ScheduledFullCycle считает от due time, fullCycle — от фактического начала source обработки.
В unpaced режиме due times одинаковы, ingress означает положение внутри пачки.

Allocations уменьшились на34,67–34,69% во всех шести парах. Elapsed уменьшился во всех:
38,03–43,82% unpaced,39,76–42,10% при10000/s. Критерий принят. Эти локальные результаты
не гарантируют такой же выигрыш на иных workloads/trace lengths/hosts.

Все12trials: correctnessPASS;2048sent/completed/fills; outstanding/gatewayQueued/
rejected/notSent/droppedExternal=0. Authority checksum совпал между trials и с прежней
W2trace: `19e3e9aeea65523f7125e154a01ca1c6c7a006c842764310cf77afc3a1500f2b`.
Проверены663manifest entries и12authority hashes.

Проблема производительности остаётся: около1ms/event вместо бюджета100µs при10000/s,
около2,49MB allocations/event, histories растут. Warmup256 и finite trace2048 не доказывают
steady state. p99.9 здесь имеет около2tail observations, выводов по нему нет.
Абсолютные времена между историческими сериями не служат A/B; сравниваем текущие пары.

## Артефакты и повторение

[Raw12trials](raw), [таблица](summary.csv), [парные разности и medians](comparison.json),
[лог](run.log), [preflight](java-preflight.json), [baseline verification](baseline-verification.txt).
Compiled variants/source snapshots и sha256 manifests: [before](before), [after](after).

Используется [runner и инструкция предыдущего шага](../2026-11-13-snapshot-step2/README.md):
capture before, изменение/build/tests, capture after, затем compare в новом output directory.
[summarize.py](../snapshot-step2/summarize.py) рассчитывает парные изменения и проверяет hashes.
Frozen artifacts и existing trials не перезаписываются.

Следующая оптимизация этим шагом не начата. По коду ещё остаются tracker view copies,
transaction candidate copies и полный snapshot в strategy inventory; следующий кандидат
требует отдельного согласования и измерения.
