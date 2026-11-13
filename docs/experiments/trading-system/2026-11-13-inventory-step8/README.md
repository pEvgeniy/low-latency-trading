# Шаг 8: inventory без полного risk snapshot

13 ноября 2026. По запросу пользователя текущий JFR-анализ закоммичен как
`03abd17c`,затем Codex исправил один подтверждённый caller:QuoteManager.inventory.
Incremental accounting иостальные snapshot callers не реализовывались.

## Гипотеза и изменение

В предыдущих measured-owner recordings inventory→risk.snapshot занимал12–15%
CPU samples. Inventory использовал только одну account/symbol Exposure,но snapshot
перестраивал reservations map,immutable snapshot ивычислял reconciliation predicate.
Гипотеза:narrow read сохранит значения inventory без копирования истории.
Критерий:correctness/replay PASS,теже accepted states,снижение B/event во всех3парах
иотсутствие выбранного snapshot caller в контрольном measured JFR.

Добавлен synchronized `PreTradeRiskManager.positionExposure(account,symbol)`:
lookup во внутренней immutable positions map с одним PositionKey;возвращается
immutable Exposure илиnull для отсутствующей cell. Expected O(1) lookup,без map
copy или reconciliation scan. Не объявляется allocation-free:PositionKey может
выделяться,как ираньше при lookup после snapshot.

QuoteManager.inventory использует этот read;zero-inventory branch иmanagedLeaves
сохранены. Getter берёт тотже risk monitor,что mutations ипрежний snapshot.
Exposure record immutable,её можно удерживать после последующих publications.
Новых threads/locks/caches нет. Compound inventory+managedLeaves queries по прежнему
подчиняются single-owner contract QuoteManager;несколько reads не объявляются
новым атомарным snapshot. Чтение не dispatch,не reconcile ине включает trading.

Полный snapshot API сохранён для других callers. Constructor/nextRequestId/
exception paths стратегии этим шагом не переписывались;полного устранения snapshots
из всей системы илидругих workloads не заявляется.

## Correctness

System build/preparePerformance/verifyIsolation/simulationDemo PASS:79test executions,
failures/errors/skipped0. R1–R4 exact replay/oracles PASS,все4прежних SHA-256 сохранены.
[Validation log](validation.log),[test summary](validation-summary.json).

Три новых tests проверяют absent cell/zero inventory,unknown keys,read-only state/
journal/queue/dispatch;reserved→accepted→partial fill→filled inventory с равенством
полного snapshot;старый Exposure не меняется;послеhalt read не reconcile/reenable.

## Прогретые пары

Before sources/classes поhashes совпали с report-step7 after:
[baseline verification](baseline-verification.txt). Архивные runs не переписаны.
DIRECT/W2/CAPACITY/FIFO,10000/s,2048measured+256localwarmup,seed2402,capacity1024,
scalar telemetry,HdrHistogram probes=true,windowEvents256,transaction timers=false.
Windows11,Corretto21.0.4+7-LTS,heap256–768MiB,безJFR/GC/compiler tuning вA/B.

Наfork новая JVM:5disposable traces+3late repeats,каждая с fresh business state.
Три пары A/B,B/A,A/B;каждая строка используетmedian3late repeats своей JVM.
Повторы внутри JVM не считаются independent forks;5disposable не доказательство
steady state. Tests/анализ/другие benchmarks не выполнялись одновременно сtrials.
Java preflight не обнаружил activity;иной OS noise не исключён.

| Пара | До,µs/event | После,µs/event | Снижение elapsed | Снижение B/event |
|---|---:|---:|---:|---:|
| 1 | 1073,48 | 947,75 | 11,71% | 8,14% |
| 2 | 1027,84 | 935,23 | 9,01% | 8,07% |
| 3 | 1044,83 | 930,76 | 10,92% | 8,06% |

Medians of fork medians:

| Метрика | До | После |
|---|---:|---:|
| Вся пачка2048,ms | 2139,82 | 1915,35 |
| Пачка/2048,µs/event | 1044,83 | 935,23 |
| Owner B/event | 1 336 832 | 1 228 979 |

Критерий allocations/correctness принят;elapsed ниже во всех3парах. Это локальный
результат текущего protocol,не универсальный speedup. Абсолютные времена между
сериями меняются даже для одинакового baseline;не сравнивать напрямую с прежними
734µs и не складывать проценты этапов. Среднее здесь elapsed сdrain/source count,
не mean индивидуального fullCycle. Цели<100µs/<1ms tails/устойчивых10000/s не достигнуты.

48A/B traces:correctnessPASS,2048sent/completed/fills,outstanding/gatewayQueued/
rejected/notSent/droppedExternal0,одинпрежний authority checksum:
`19e3e9aeea65523f7125e154a01ca1c6c7a006c842764310cf77afc3a1500f2b`.
Проверены48authority binaries и699before/after manifest entries.

## Контрольный JFR после A/B

Отдельная JVM с темиже trace/warmup parameters,phase markers/owner CPU,
JFR CPU/allocation samples;не используется для основного speed comparison.
В3late measured phases310owner CPU samples. Risk snapshot group отсутствует;
snapshot CPU/allocation callers lists пусты. Это согласуется с удалённым вызовом
inventory в коде;sampling не является точным счётчиком всех вызовов произвольной
системы,иsetup/oracle/другие workloads в этот вывод не входят.

Текущие exclusive CPU groups:calculate152samples(49,0%),tracker.copy68(21,9%),
matching.state.copy31(10,0%),strategy.ledger.copy20(6,5%),preview4(1,3%),other35.
Расчёт accounting по всей истории остаётся главным кандидатом;он не менялся.
Изменение долей между разными recordings не равно ускорению метода.

8JFR traces тожеcorrectnessPASS с темжеchecksum,8authority hashes и350manifest
entries проверены. Итого48timing+8diagnostic=56valid traces.
[Recording](jfr/raw/default-full-0/profile.jfr),[focused analysis](jfr/raw/default-full-0/focused-analysis.json),
[JFR summary/verification](jfr/analysis.json),[settings/snapshot](jfr).

## Артефакты

[Summary48phases](summary.csv),[fork medians](forks.csv),[pairs/hash verification](comparison.json),
[raw](raw),[preflight](java-preflight.json),frozen snapshots:[before](before),[after](after).
[Runner copy](runner.py),[analyzer copy](analyzer.py).
Использован report-step7 runner только сkind=timing;generic analyzer получил guard
для datasets без probe rows. Архивные script copies/results не менялись.
JFR run/analyze использует existing jfr-current tools,копии/settings сохранены вjfr.
Existing variants/forks не перезаписывать.

Следующий structural шаг —incremental accounting поbefore/after заявки с сохранением
checked arithmetic/scope aggregates/failure atomicity. Он требует отдельного согласования;
здесь исправлен только inventory read.
