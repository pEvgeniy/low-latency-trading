# Шаг 6: counts/time transaction work и O(1) публикация bindings

13 ноября 2026. По запросу пользователя CPU/JIT diagnostics закоммичены как
`144f9479`,затем Codex измерил entries/time трёх участков и выполнил одно
performance изменение. Цель — проверить источник роста costs на конкретной работе,
сохранив rejection atomicity,recovery и account ownership.

## Диагностические счётчики

JDK-only `org.hft.telemetry.TransactionProbe` включается только startup property
`-Dllt.transactionDiagnostics=true`. Это primitive per-thread calls/entries/nanos,
snapshot возвращает копию9longs,без доступа к domain collections. Новых threads,
callback hooks/locks/dependencies нет;runtime по умолчанию выключен.
Счётчики относятся к успешно завершившимся calls;в измеряемом W2 все calls успешны.

В Window checkpoints сохраняются дельты transactions.csv. Определения entries:

- copy:сумма sizes четырёх source maps,переносимых в tracker candidate;
- calculate:число orders,по которым пересчитывается accounting;
- commit:число map entries,переносимых двумя copy/putAll операциями;clear/bucket
  traversal не включены,поэтому это не счётчик всех memory reads.

Elapsed nanos вокруг метода — inclusive wall time,с возможным GC/OS interruption,
не чистое CPU time. Record overhead находится за пределами этого локального timer,
но попадает в E2E. Не складываем разные definitions entries как число уникальных
объектов. Clock overhead особенно заметен после упрощения commit.

Probe runs идут отдельно от unprobed timings. Все A/B binaries имеют одинаковые
probe hooks;в основном A/B property=false,нет per-call record или snapshot.
Это не заявление о математически нулевом overhead disabled branches.

## Подтверждение роста работы

Каждая trace:256localwarmup+2048measured events;на входе measured phase256исторических
заявок,на выходе2304. Каждое W2 событие даёт reserve+accepted+fill transitions.
Поэтому каждый из трёх участков вызывается6144раз за measured trace.
Runner независимо проверяет точные суммы на каждом probe повторе:

| Работа за2048events | До | После |
|---|---:|---:|
| Tracker copied entries | 31 455 232 | 31 455 232 |
| Orders visited в calculate | 7 867 392 | 7 867 392 |
| Bindings copied entries в commit | 15 734 784 | **0** |
| Calls каждого участка | 6144 | 6144 |

Пример роста по окнам256events до изменения:

| Участок | Entries первого окна | Entries последнего окна | Median времени за всю trace,ms |
|---|---:|---:|---:|
| tracker.copy | 1 175 299 | 6 700 797 | 1101,19 |
| risk.calculate | 294 272 | 1 675 648 | 956,45 |
| risk.commit | 588 544 | 3 351 296 | 371,24 |

Это3поздних probe repeats одной JVM,не3независимых forks. После изменения median
commit timer≈0,42ms суммарно на6144calls;точность clocks/observer cost ограничивает
смысл sub-microsecond оценки короткого метода. Основное доказательство эффекта —
нулевые copied entries и отдельный E2E A/B. На границе окна ответ последнего source
может быть применён в следующем окне;final drain включён,whole-trace counts точны.

Итак,удорожание внутри trace связано с реальными миллионами переносов/посещений
истории,а не только с абстрактным предположением о большом массиве или cache.
Это не объясняет полностью отдельную cold/warm JIT divergence на fresh state.

## Изменение и инварианты

Раньше commit клонировал bindings в LinkedHashMap,очищал активную map и переносил
entries обратно. Теперь под тем же risk monitor публикуется ссылка на bindings.
Вызовы private commit получают только owner-internal map:либо существующую active
map,либо изолированный reserve candidate. Она не выдаётся наружу и не мутируется
после публикации;следующий reserve готовит отдельную копию до проверок.

Все validation/calculation/allocation для candidate происходят до commit.
Три field assignments выполняются под прежним monitor,без новой unlock/check/send
границы. Нет пользовательского callback между assignments. VM failures по прежнему
исключены из domain failure atomicity contract. Accounting snapshots остаются immutable.
Сам commit теперь O(1) вместо O(number of bindings);вся transaction остаётся O(history)
из-за остальных copies/calculations. Risk/matching semantics иjournal не переписаны.

## Tests

System build/preparePerformance/verifyIsolation/simulationDemo PASS:71test executions,
failures/errors/skipped0. R1–R4 exact replay/oracles ипрежние4SHA-256 PASS.
[Final log](validation-after.log),[test summary](validation-summary.json).
Три новых tests:публикации двух аккаунтов иLocalNotSent с сохранением старых bindings;
rejected portfolio candidate без state/journal leak иID reuse другим аккаунтом;
reconcile обоих аккаунтов с сохранением дальнейшего reserveCancel routing/replay.

Probe assertions на всех16diagnostic traces проверили6144calls/operation иожидаемые
числа entries,включая0commit copied entries после правки. Default test build проверяет
поведение с probes disabled;enabled путь отдельно проверен реальными runs/oracles.

## Прогретый A/B без transaction probes

DIRECT/W2/CAPACITY/FIFO,rate10000,seed2402,2048measured+256localwarmup,
scalar telemetry,probes=true(HdrHistogram),windowEvents256,transactionDiagnostics=false.
Это разные switches:latency probes остаются включены,локальные transaction timers выключены.
Windows11,Corretto21.0.4+7-LTS,heap256–768MiB. Никаких JFR/C1/GC tuning flags.

На каждый timing fork новая JVM:5disposable traces на новых instances,затем3measured
repeats также с fresh business state. По3JVM каждого binary,порядок A/B,B/A,A/B.
В таблице каждый fork сначала агрегирован median3late repeats;между JVM —3пары.
Повторы внутри JVM не считаются независимыми наблюдениями.

| Пара | До,µs/event | После,µs/event | Снижение elapsed | Снижение B/event |
|---|---:|---:|---:|---:|
| 1 | 1537,03 | 1321,42 | 14,03% | 16,14% |
| 2 | 1515,45 | 1336,18 | 11,83% | 16,11% |
| 3 | 1531,62 | 1358,54 | 11,30% | 16,15% |

Medians of fork medians:

| Метрика | До | После |
|---|---:|---:|
| Пачка2048,ms | 3136,76 | 2736,49 |
| Пачка/2048,µs/event | 1531,62 | 1336,18 |
| Owner B/event | 2 094 600 | 1 756 442 |

Критерий принят:allocations ниже во всех3парах,прежний accepted state/replay;
также локально измерено снижение elapsed во всех3парах. Это не гарантия такого
же выигрыша на других workloads,hosts или объёмах истории. P99 target этим не доказан.
Средняя стоимость —elapsed с drain/source count,не среднее fullCycle histogram.

Всего2probe JVM+6timing JVM,каждая8traces=64valid traces. Все:
2048sent/completed/fills,correctnessPASS,outstanding/gatewayQueued/rejected/notSent/
droppedExternal=0,authority hash прежний:
`19e3e9aeea65523f7125e154a01ca1c6c7a006c842764310cf77afc3a1500f2b`.
Проверены64authority binaries и693frozen manifest entries. Tests/другие benchmarks/
CPU analysis не выполнялись одновременно с trials;Java preflight не обнаружил activity.
Другой OS noise не исключён. Before probe выполнен отдельно до code change.

## Артефакты и ограничения

[All phases](summary.csv),[independent fork medians](forks.csv),[pairs/verification](comparison.json),
[probe totals/windows](probe-summary.csv),[raw64traces](raw),[preflight](java-preflight.json),
frozen binaries/sources/manifests:[before](before),[after](after).
[Runner copy](runner.py),[analyzer copy](analyzer.py),live [tools](../bindings-step6).
Capture variants через прежний snapshot-step2 runner после build;затем новый runner
запускает один fork с `--kind probe|timing --variant before|after --fork N`.
Existing variants/forks не перезаписывать. Analyzer проверяет hashes/oracles исчитает
pairs,transaction counts независимо проверяются самим runner.

Цель10000/s,<100µs average с запасом,<1ms scheduled p99 **не достигнута**.
Прогретый after≈1336µs/event,истории остаются растущими. Старые≈790µs были другим
short/fresh-JVM протоколом;они не служат baseline этого A/B. Counts подтверждают,
что основной нерешённый объём —31,5млн tracker entry copies и7,87млн visits в calculate
на2048events. Следующее изменение этих участков требует отдельного согласования;
оно здесь не реализовано.
