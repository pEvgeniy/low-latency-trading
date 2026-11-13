# Шаг 11: incremental accounting для New reservation

Текущий warmed W2 A/B: **406,01 → 324,69 µs/event** и
**502215 → 278843 B/event** по medians независимых fork medians.
Обработка accounting states **2630656 → 10240**. Все correctness checks PASS.
Цель <100 µs/event и scheduled p99 <1 ms пока не достигнута.

## Гипотеза и критерий принятия

После шага 10 New не копирует tracker, но каждый раз создаёт полный orders preview
и заново рассчитывает exposure всей истории. Гипотеза: delta одного New order,
account/symbol cell и global/account/instrument scopes уменьшит обработку истории
и allocations W2. Полное копирование account bindings в этом шаге сохранено.

Критерий: прежняя correctness/authority checksum и atomic rejection, исчезновение
full New scans в probe counts, устойчивое снижение allocations в трёх A/B парах.
При изменении limits diagnostics, overflow/replay semantics или публикации
непроверенного кандидата изменение отклоняется. Время рассматривается отдельно,
без обещания фиксированного ускорения или достижения общего target.

## Контракт и обоснование

PreparedNew.order() возвращает immutable OwnOrder после проверки owner/version.
Risk получает для него OrderExposure, добавляет reserved quantity только на его
стороне и notional в одну account/symbol cell. Position прежний. Общий helper
accountingChange вычисляет worstLong/worstShort и заменяет вклад cell в трёх
scope totals через checked subtract-old/add-new. Он также используется report
delta; прежний full report fallback сохранён.

Новая заявка добавляется в конец истории с CumQty=0. Поэтому все уже проверенные
insertion-order signed position prefixes остаются прежними, новый prefix равен
последнему. В отличие от report, для New не нужен conservative count×maxCum
fallback. Текущий maxCum не меняется, фактический count растёт при commit; будущие
reports используют прежнюю bound проверку с новым count. Остальные суммируемые
qty/notional и scope worst magnitudes неотрицательны: если итог представим,
промежуточные unsigned sums также представимы. Все add/subtract/multiply/abs
остаются checked, без saturation или обхода arithmetic rejection.

Новые immutable значения готовятся без mutation live maps. portfolioLimits
проверяет подготовленный global и подставляет новые account/instrument scopes
в прежний порядок checks; остальные scopes читаются из текущего accounting.
Capability/Slot также создаются до публикации. Только затем под тем же risk monitor
commitNew публикует tracker, общий commitAccountingChange обновляет private maps,
публикует bindings/accounting, затем reservation. Нет callbacks/unlock между ними.
Как и в baseline, VM allocation failures вне контракта.

Full snapshots продолжают detach всех maps и содержат immutable values; старые
snapshots/Exposure не меняются. Новые position/order keys могут вызывать map resize.
Средняя стоимость accounting delta O(1); portfolio checks O(accounts+instruments).
Весь reserveNew остаётся O(n) из-за tracker reconciliation scans и bindings copy.
Matching/strategy, history retention, Cancel/Replace/recovery не оптимизировались.
Их full calculations сохранены. Main JDK-only и isolation не менялись.

Ранее и сейчас один risk monitor сериализует check+reserve и dispatch; его unlock
happens-before следующему lock другого caller. Tracker сам остаётся single-owner.
Concurrency test — regression evidence, не формальное доказательство.

## Проверки

`validation.log`: :trading-system:build, preparePerformance, simulationDemo PASS;
verifyIsolation PASS. `validation-tests-final.log`: финальные дополненные tests PASS.
JUnit XML сохранены в tests/, totals в verification.json: 90 test executions,
failures/errors/skipped=0. R1–R4 exact replay/oracles сохранили прежние SHA-256:

| Run | SHA-256 |
|---|---|
| R1 | 3646ef47a98967f2ca5c87a195fb172a5a7f18bbab20372e9d89c02efd614038 |
| R2 | 4bab2c8ffd2152831378831168f436a99a26f903115b5b6036a13c4c2c53236e |
| R3 | 3f67c6dbca41083aed5f687910fb5379571cdd4e3f3ca004263a51957c996dca |
| R4 | 3528fca968cf35d65097972e865892211fd48e857e93d440364435248f6053ad |

Четыре новых tests:

- 80 New roots, два accounts/два symbols, BUY/SELL, fills, pending Replace,
  локально неотправленные заявки и release. После transitions independent full
  BigInteger model восстанавливает exposure/scopes из immutable lifecycle snapshots;
  production accounting для вычисления ожидаемых сумм не используется. Старый full
  snapshot остаётся прежним. Journal replay даёт прежний lifecycle state.
- MAX_POSITION/MAX_OUTSTANDING_NOTIONAL на global/account/instrument: проверены
  exact reason/scope, отсутствие publication и повторный approval того же ID
  после release. Проверяются и существующая, и новая account/symbol cell.
- Long.MAX_VALUE exact boundary и следующее overflow на cell/cross-cell scopes
  для BUY/SELL. Отказ сохраняет orders, journal, reservations и весь snapshot.
- Два concurrent New на общий budget1 дают ровно один approval и одну publication.

PreparedNewTest дополнен проверкой stale order() getter. Прежние report prefix
overflow/fallback, pending Replace/fill races, account bindings, LocalNotSent и
recovery tests также прошли. Before main sources побайтово совпадают с after шага10.

## Результаты

| Пара JVM | Before µs/event | After µs/event | Снижение времени | Before B/event | After B/event | Снижение allocations |
|---|---:|---:|---:|---:|---:|---:|
| 0 | 376,34 | 338,60 | 10,03% | 502215 | 280507 | 44,15% |
| 1 | 409,08 | 292,33 | 28,54% | 502975 | 278843 | 44,56% |
| 2 | 406,01 | 324,69 | 20,03% | 502023 | 278577 | 44,51% |
| Median fork medians | 406,01 | 324,69 | 20,03% | 502215 | 278843 | ≈44,48% |

Median measured batch elapsed (2048 source events с drain) 831,51 → 664,96 ms.
Это не 325 µs на весь batch: 324,69 µs — его средняя стоимость на source event.
Timing улучшился во всех трёх парах, но точный процент зависит от JVM/OS noise;
steady-state acceptance не объявляется. С предыдущими сериями сравнивать absolute
timing напрямую или суммировать проценты нельзя.

Отдельные probe runs, точные counts в каждой фазе:

| Operation | Before calls / entries | After calls / entries |
|---|---:|---:|
| tracker.copy | 0 / 0 | 0 / 0 |
| risk.calculate | 6144 / 2630656 | 6144 / 10240 |
| risk.commit | 6144 / 0 | 6144 / 0 |

Before: 2048 full New calculations посещают 2622464 order states,
4096 report deltas ещё8192 before/after states. After: New учитывает2048 одиночных
states, report deltas прежние8192. Entries — логическое число обработанных
states, не memory reads или unique orders. Операции/counters не меняют business
workload; transaction timers отключены во всех основных timing forks.

Рост сохраняется. Medians по девяти late timing traces каждого варианта:

| Метрика | Before | After |
|---|---:|---:|
| Первое окно256, µs/event | 175,18 | 126,37 |
| Последнее окно256 с drain, µs/event | 620,57 | 487,10 |
| Первое окно, B/event | 169694 | 102673 |
| Последнее окно, B/event | 828731 | 451121 |
| fullCycle p99, µs | 913,41 | 872,45 |
| scheduledFullCycle p99, ms | 608,17 | 435,68 |

Window averages включают boundary overhead, последнее — drain; это не request
percentiles. Здесь medians отдельных окон и trace percentiles, не pooled histogram
и не medians fork medians основной таблицы. Хотя fullCycle p99 median <1 ms,
scheduledFullCycle включает lateness и остаётся на сотнях ms. Target не выполнен.

64 valid traces (16 probe +48 timing), в каждом2048 sent/completed/fills,
0 rejected/notSent/dropped/outstanding/queued-at-end. Проверены64 authority
binaries и709 frozen manifest entries; window sums точно совпали с whole-phase
elapsed и owner allocated bytes. Общий authority SHA-256:
`19e3e9aeea65523f7125e154a01ca1c6c7a006c842764310cf77afc3a1500f2b`.

Критерий correctness/counts/allocations выполнен. Рост history остаётся в bindings
copy, reconciliation scans, matching/strategy copies. Их точные текущие CPU доли
в этом шаге не измерялись. Следующий небольшой кандидат — убрать bindings copy
при New; для выбора более крупного изменения полезен новый scoped JFR.

Таблицы/raw: [comparison.json](comparison.json), [summary.csv](summary.csv),
[forks.csv](forks.csv), [probe-summary.csv](probe-summary.csv),
[windows-and-tails.csv](windows-and-tails.csv).

## Протокол измерения

Before собран из commit 822a3a9c до изменений. Frozen classpaths/sources и SHA-256
manifests находятся в before/after. DIRECT/W2/CAPACITY, FIFO, offered rate=10000,
count=2048, local warmup=256, capacity=1024, seed=2402, scalar telemetry, windows256.
Каждая JVM: 5 disposable full prewarm traces +3 late measurements; новый business
state в каждом trace. Это не доказательство steady state JVM.

Xms256m/Xmx768m, без JFR и изменения JIT flags. Сначала отдельная probe JVM на
вариант (transactionDiagnostics=true), затем три независимые timing пары без
transaction timers: before/after, after/before, before/after. Median трёх late
repeats внутри JVM, далее medians трёх fork medians и парные изменения. Tests
и другие benchmark нагрузки одновременно с timing не запускаются. Preflight
проверяет Java CPU activity; OS noise этим полностью не исключается.

µs/event = elapsed всего measured loop+drain /2048 source events. B/event —
owner allocated bytes/source count, не retained heap. Offered расписание даёт
один event каждые100 µs; общий owner может опоздать. scheduledFullCycle включает
lateness относительно due time, fullCycle начинается при фактической обработке.
Короткие traces не доказывают устойчивые10000/s или целевые tails.

## Воспроизведение

```powershell
.\gradlew.bat :trading-system:build :trading-system:preparePerformance :trading-system:simulationDemo
python docs/experiments/trading-system/snapshot-step2/run.py capture --output <NEW-RUN-DIR> --variant before
# Реализация/проверки after, затем capture --variant after в новый run directory.
python docs/experiments/trading-system/new-accounting-step11/run.py --output <NEW-RUN-DIR> --variant before --kind probe --fork 0
python docs/experiments/trading-system/new-accounting-step11/run.py --output <NEW-RUN-DIR> --variant after --kind probe --fork 0
# Далее --kind timing для пар0..2 в указанном выше порядке.
python docs/experiments/trading-system/new-accounting-step11/analyze.py <NEW-RUN-DIR>
```

Не перезаписывать существующие raw/sources/manifests. Exact scripts сохранены
рядом с отчётом; command.json/exit.json/stdout.log и sequence.csv находятся в
каждом fork, summaries/windows/latencies и authority binary — в каждой фазе.
