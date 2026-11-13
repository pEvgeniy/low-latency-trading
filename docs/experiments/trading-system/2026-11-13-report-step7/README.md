# Шаг 7: prepared report вместо полного tracker copy

13 ноября 2026. По запросу пользователя bindings step закоммичен как `e5e8b2d6`,
затем Codex реализовал один следующий performance шаг для native/FIX reports.
Matching,command reservation,reconcile иформулы accounting не переписаны.

## Гипотеза и контракт

Ранее каждый report копировал tracker с четырьмя maps,применял report к candidate,
рассчитывал accounting,публиковал candidate. Гипотеза:для изменения одной заявки
можно подготовить immutable delta иjournal branch,проверить accounting до публикации,
а затем обновить одну заявку/одну dedup entry под прежним monitor.
Критерий принятия:correctness/replay PASS,одинаковый authority state,снижение
tracker copy counts/entries иowner B/event во всех3warmed A/Bпарах.
Elapsed проверяется отдельно,без гарантии ускорения или принятия steady-state target.

`OrderLifecycleTracker.PreparedReport` —owner-bound capability с immutable before/
after order,event,dedup key,ожидаемым journal size иподготовленным journal fork.
`prepareReport` использует прежние execution/nativeUpdate/cancelReject validations,
ничего не публикует;exact duplicate возвращает Optional.empty.
`orders()` создаёт detached immutable accounting input,заменяя ровно один order,
иостаётся O(n). Полный accounting по всей истории остаётся прежним.

Risk сначала рассчитывает proposed accounting по preview. Только после успеха
`commitReport` публикует order,dedup entry иjournal,затем private risk commit
публикует accounting. Весь transition держит существующий risk monitor,без callbacks
или unlock между проверками/публикацией. Stale/foreign plan отвергается до mutations:
owner identity,journal size иbefore order identity проверяются. Journal size уже
монотонен при успешных updates;новый cached version counter не введён.

Подготовка order иjournal node может allocate,но до публикации. Во время map put
возможны VM allocation failures,как ираньше;VM failures по прежнему исключены из
domain failure atomicity contract. Для обычных validation/arithmetic errors
активный report не публикуется. Доступ кmaps/nodes наружу не выдан,plan одноразовый
иowner-only. Public tracker.on(report) использует тотже путь,без двойного journal append.
Copy/replay/immutable snapshot contracts сохранены;legacy reports иnative updates
используют прежние rules. Recovery/connection/halt events продолжают работать через
полный candidate,атомарный reconcile всех orders не менялся.

Point map publication amortized O(1),возможны HashMap resizes. Accounting preview и
calculation остаются O(history),reserveNew по прежнему копирует tracker. Это не
превращение всей обработки сообщения в O(1) и не решение bounded history retention.

## Correctness

System build/preparePerformance/verifyIsolation/simulationDemo PASS:76test executions,
failures/errors/skipped0. R1–R4 exact replay/oracles PASS,все4SHA-256 прежние.
[Final log](validation-final.log),[test summary](validation-summary.json).

Пять новых tests покрывают:

- discard без изменения state/dedup/journal,immutable preview,независимую copy,
  exact duplicate no-op,conflicting duplicate иreplay;
- foreign/stale/reused plans без частичной публикации;
- FIX New/Trade,обычный CancelReject иUnknown Order uncertainty с сохранением pending;
- valid SELL acceptance,после которого fixed-point accounting overflow:report не
  публикуется,старый order/price/accounting остаются,добавляется только recovery Halt;
- risk duplicate без изменений иconflict с одним recovery Halt.

Первый test run выявил неверный CancelReject fixture(reason1 при partial status).
Production semantics не менялись:fixture исправлен на ordinary reason0,иотдельно
в томже test проверен Unknown Order reason1. [Исходный failed log](validation.log).

## Probe:что именно перестали копировать

Отдельные diagnostic forks с transactionDiagnostics=true,не используются для
основного time comparison. По5disposable+3late repeats на fresh instances.
На каждой trace runner независимо проверяет точные counts:

| За2048measured events | До | После |
|---|---:|---:|
| tracker.copy calls | 6144 | 2048 |
| tracker copied entries | 31 455 232 | 10 481 664 |
| calculate calls | 6144 | 6144 |
| calculate visited orders | 7 867 392 | 7 867 392 |
| risk.commit calls | 6144 | 6144 |
| bindings entries copied вcommit | 0 | 0 |

Удалены tracker copies при accepted/fill,оставлены при reserveNew. Accounting work
по числу orders не уменьшалось,preview по прежнему materializes full order list.
Timer samples —inclusive wall time,observer/GC effects возможны;counts не зависят
от оценки CPU samples. [Probe totals/windows](probe-summary.csv).

## Прогретый A/B

Baseline source/classes поhashes совпадают с предыдущим verified after:
[baseline verification](baseline-verification.txt). Это важно:абсолютные времена
того же binary между сериями заметно меняются,поэтому сравниваем только текущие пары.
Причина межсерийного расхождения не установлена,оно не приписывается этой правке.

W2/DIRECT/CAPACITY/FIFO,rate10000,seed2402,2048measured+256localwarmup,
capacity1024,probes=true(HdrHistogram),windowEvents256,transactionDiagnostics=false,
без JFR или изменённых compiler/GC flags. Windows11,Corretto21.0.4+7-LTS,
heap256–768MiB. Накаждый fork новая JVM,5disposable traces+3late measured repeats,
каждая trace с новым business state.5rounds не гарантируют steady state.
Порядок A/B,B/A,A/B;сначала median3late repeats каждой JVM,затем3fork пары.

| Пара | До,µs/event | После,µs/event | Снижение elapsed | Снижение B/event |
|---|---:|---:|---:|---:|
| 1 | 831,71 | 779,61 | 6,27% | 23,90% |
| 2 | 905,46 | 734,37 | 18,90% | 23,84% |
| 3 | 856,93 | 728,88 | 14,94% | 23,78% |

Medians of fork medians:

| Метрика | До | После |
|---|---:|---:|
| Пачка2048,ms | 1754,98 | 1503,99 |
| Пачка/2048,µs/event | 856,93 | 734,37 |
| Owner allocated B/event | 1 756 402 | 1 337 744 |

Критерий correctness/counts/allocations принят;во всех3парах elapsed также ниже.
Время имеет существенный разброс:например,late repeats timing0-after1664/1597/1292ms.
Это локальное свидетельство,не точная универсальная оценка time gain.
Не складываем проценты разных шагов;прежние1336µs/event другого run не baseline здесь.
Среднее —elapsed сdrain/source count,не mean индивидуальных fullCycle samples.
P99 target идлительная устойчивость не доказаны.

8JVM(2probe+6timing)×8traces=64valid traces. ВсеcorrectnessPASS,
2048sent/completed/fills,outstanding/gatewayQueued/rejected/notSent/droppedExternal0,
одинпрежний authority hash:
`19e3e9aeea65523f7125e154a01ca1c6c7a006c842764310cf77afc3a1500f2b`.
Проверены64authority binaries и696frozen manifest entries. Tests/CPU analysis/другие
benchmarks не выполнялись одновременно сtrials. Java CPU preflight не показал activity;
иной OS noise не исключён.

## Артефакты и следующий кандидат

[Summary64phases](summary.csv),[fork medians](forks.csv),[pairs/verification](comparison.json),
[raw](raw),[preflight](java-preflight.json),frozen snapshots/manifests:[before](before),[after](after).
[Runner copy](runner.py),[analyzer copy](analyzer.py),live [tools](../report-step7).
Capture variants через snapshot-step2 runner после build. Новый runner запускает
один fork сkind probe/timing ипроверяет counts/oracle;analyzer считает paired medians
ипроверяет source/class/authority hashes. Existing runs не перезаписывать.

Цель10000/s,<100µs average сзапасом,<1ms scheduled p99 не достигнута. Основная
сохранившаяся работа —accounting recalculation по всей истории иreserveNew tracker copy.
Следующий кандидат требует отдельного шага с темиже correctness boundaries;
в этом изменении incremental accounting не реализовано.
