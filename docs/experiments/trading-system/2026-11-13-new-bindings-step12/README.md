# Шаг 12: reservePreparedNew без копирования accountsByRoot

Изолированный warmed W2 A/B: **285,01 → 246,12 µs/event** и
**279365 → 217357 B/event** по medians независимых fork medians. На истории8192
diagnostic exclusive allocations reservePreparedNew **393520 → 168B**.
Correctness сохранена; цель<100µs/event и scheduled p99<1ms не достигнута.

## Гипотеза и критерий

History Growth Profiling подтвердил growing allocation в reservePreparedNew:
около394KB на history8192. Для incremental accounting временная копия bindings
больше не нужна. Гипотеза: вставка только нового binding после проверок уберёт
эту O(N) копию и снизит W2 allocations. Остальные hotspots в этом patch не меняются.

Принимаем только при сохранении exact correctness/checksums, отказе без publication,
account bindings, shared-budget semantics и unknown-send commitments; allocations
должны снизиться во всех трёх A/B парах. Timing оценивается отдельно, без обещания
фиксированного процента ускорения или достижения target.

## Контракт изменения

prepareNew, accounting delta, portfolio limits и создание capability/Slot выполняются
до mutation bindings. Затем commitNew публикует tracker, accountsByRoot.put добавляет
один binding, commitAccountingChange публикует accounting и reservations.put — token.
Всё под прежним synchronized risk monitor, без callbacks/unlock и последующей
fallible validation. Immutable String keys/values не вызывают пользовательский код.
Как и baseline, VM allocation failures вне rollback contract.

Неуспешные validation/overflow/limits не изменяют tracker/bindings/accounting/journal/
reservations. Дублированный ID отклоняется до commitNew. Unknown send происходит
после successful reserve и сохраняет binding/reservation/exposure до trusted recovery.
Locally not-sent New сохраняет исторический binding и consumed ID, освобождая только
liability прежним способом. Binding map остаётся private owner-held; наружу он не
выдаётся. Public snapshots и immutable reservation.account сохраняют прежний смысл.

Cancel/Replace и recovery paths сохранены, включая их текущие candidate copies.
Они могут публиковать новую внутреннюю bindings map; следующий New изменяет уже её
под тем же monitor. Между callers unlock/lock сохраняет happens-before и atomic
check+reserve. Concurrent test — regression evidence, не доказательство всех interleavings.

Добавление binding ожидаемо amortizedO(1), resize всё ещё возможен. Весь reserveNew
остаётся O(N) из-за tracker scans; matching/strategy histories также растут.
History retention, schemas, JVM flags и correctness checks не меняются.

## Эксперимент

Before/after frozen classpaths и sources с SHA-256 manifests. Before содержит
прошлый incremental New accounting и тот же HistoryGrowth harness. В main меняется
только reservePreparedNew; matching/ledger/tracker sources одинаковы.

Основной A/B: DIRECT/W2/CAPACITY, rate10000, count2048, warmup256, capacity1024,
seed2402, FIFO, scalar telemetry, window256. Три независимые JVM пары A/B,B/A,A/B;
в каждом fork5disposable prewarm traces+3late measurements, fresh state. Heap256m–768m,
без JFR/javaagent/transaction timers. Median3late/fork, затем median3fork medians.

Отдельно diagnostic HistoryGrowthMain/исправленный agent: подготовленные N0..8192,
один New→fill cycle N→N+1,3fresh repeats/size/variant. Setup/checker/replay вне timer.
Agent тот же, что stages-1 предыдущего исследования; method exclusive bytes позволяют
проверить исчезновение bindings clone при8192. Diagnostic timing не подмешивается
в основной A/B и не объявляется production CPU временем. Read-only controls отдельные,
unused scalar query results сохраняют прежнее ограничение их loop timing.

## Correctness и review

System build/preparePerformance/simulationDemo/verifyIsolation PASS (`validation.log`).
Финальные дополненные tests: `validation-tests-final.log`, **94 test executions**,
failures/errors/skipped0; JUnit XML в tests/, totals в verification.json.
R1–R4 exact replay/oracles сохранили прежние hashes. Новые два tests проверяют:

- Unknown send после A/B reservations сохраняет оба account commitments и UNKNOWN
  token, блокирует новые заявки до authority, затем переводит token в RECONCILED.
  Последующие Cancel reservations находят исходные A/B bindings; прежний snapshot
  остаётся detached. Journal replay соответствует lifecycle.
- Одновременный одинаковый request ID из разных accounts даёт один approval и один
  DUPLICATE_REQUEST; winning account получает exposure, другой0. После submit/ACK
  Cancel использует account победителя, без второго journal entry/reservation от
  проигравшего запроса. Проверены counts и lifecycle replay.

Прежние tests проверяют limits/overflow rejection до publication, retry того же ID,
multi-account/symbol accounting, local not-sent release, shared global budget,
failed/successful recovery и detached snapshots. Это не новые artificial safety
gates: все прежние бизнес-правила и checks сохранены. Main diff ограничен одним
методом reservePreparedNew. Hashes остальных main sources совпадают before/after.

## Результаты W2 без instrumentation

| Пара | Before µs/event | After µs/event | Снижение времени | Before B/event | After B/event | Снижение allocations |
|---|---:|---:|---:|---:|---:|---:|
| 0 | 266,20 | 249,49 | 6,28% | 279365 | 217339 | 22,20% |
| 1 | 285,01 | 245,31 | 13,93% | 280832 | 217687 | 22,48% |
| 2 | 292,82 | 246,12 | 15,95% | 278904 | 217357 | 22,07% |
| Median fork medians | 285,01 | 246,12 | 13,65% | 279365 | 217357 | ≈22,20% |

Средняя стоимость = measured loop+drain elapsed /2048 source events; это не время
всего batch и не histogram mean. Median batch elapsed583,71 → 504,05ms. B/event —
allocated bytes trading owner, не retained heap. Точный timing gain не переносится
на другие histories/workloads; предыдущие325µs из другой серии не являются
baseline этого A/B. Source before тот же, абсолютный timing между сериями меняется.

Medians девяти late trace windows/percentiles каждого варианта:

| Метрика | Before | After |
|---|---:|---:|
| Первые256events, µs/event | 117,59 | 109,49 |
| Последние256events+drain, µs/event | 432,77 | 345,91 |
| Первое окно, B/event | 103660 | 84173 |
| Последнее окно, B/event | 451577 | 347533 |
| fullCycle p99, µs | 667,65 | 653,82 |
| scheduledFullCycle p99, ms | 359,14 | 294,65 |

Это отдельные trace/window medians, не pooled percentiles и не medians fork medians
основной таблицы. Window costs включают boundary overhead, последнее окно — drain.
Стоимость продолжает расти с историей. Offered schedule100µs/event опережает
обработку, поэтому scheduled latency остаётся на сотнях ms. Target не выполнен.
Пять prewarm traces не доказывают steady state JVM или длительный sustained rate.

Все48 W2 traces (6forks×8traces) завершились с2048 sent/completed/fills,
0 rejected/notSent/dropped/outstanding/queued-at-end. Проверены48 authority binaries,
726 frozen manifest entries, точное равенство window elapsed/allocation sums
whole phase. Общий authority SHA-256 прежний:
`19e3e9aeea65523f7125e154a01ca1c6c7a006c842764310cf77afc3a1500f2b`.

## Проверка конкретного hotspot на history8192

| Diagnostic metric | Before | After |
|---|---:|---:|
| reservePreparedNew exclusive B | 393520 | 168 |
| Whole cycle allocated B | 1649112 | 1255944 |

Removed method allocations **393352B** соответствуют исчезновению history clone;
остаётся вставка одного binding/capability bookkeeping. Значения whole-cycle и
method medians могут немного различаться из-за других small allocations/JIT.
Эти results получены отдельной agent JVM на вариант, по3fresh repeats, без JFR.
Instrumented wall times в raw не используются для основного ускорения.

42 diagnostic authority binaries (7sizes×3repeats×2variants) проверены и совпадают
для одного N. All14 state-size counters соответствуют N→N+1; active book2 во всех
точках. Ни history retention, ни число событий для экономии allocations не уменьшались.
Критерий correctness/atomicity/allocations принят. Matching.copy, ledger и readiness
остаются отдельными согласованными следующими задачами.

## Воспроизведение

```powershell
.\gradlew.bat :trading-system:build :trading-system:preparePerformance :trading-system:simulationDemo
python docs/experiments/trading-system/snapshot-step2/run.py capture --output <NEW-RUN-DIR> --variant before
# Реализация/проверки after, затем capture --variant after в тот же новый каталог.
# Timing --kind timing --fork0..2 в порядке A/B,B/A,A/B:
python docs/experiments/trading-system/new-bindings-step12/run.py --output <NEW-RUN-DIR> --variant before --kind timing --fork 0
python docs/experiments/trading-system/new-bindings-step12/analyze.py <NEW-RUN-DIR>
# Скопировать corrected HistoryGrowth agent jar в <NEW-RUN-DIR>/history-agent.jar.
python docs/experiments/trading-system/new-bindings-step12/history.py --output <NEW-RUN-DIR> --variant before
python docs/experiments/trading-system/new-bindings-step12/history.py --output <NEW-RUN-DIR> --variant after
python docs/experiments/trading-system/new-bindings-step12/history-analyze.py <NEW-RUN-DIR>
```

Exact commands сохраняются в command.json, sources/classes — before/after,
agent source/classes/jar — history-agent/ иhistory-agent.jar. Источник agent —
исправленный agent-v2 предыдущего history experiment; его hash проверен.
Test/benchmark нагрузки не запускались одновременно; Java CPU preflight пройден,
но OS noise полностью не исключается. Frozen/raw directories не перезаписывать.

Данные: [comparison](comparison.json), [all traces](summary.csv), [forks](forks.csv),
[windows/tails](windows-and-tails.csv), [history table](history-comparison.csv),
[hotspot comparison](history-comparison.json).

Raw/history/sources после запуска не переписывать; следующий запуск в новом run dir.
