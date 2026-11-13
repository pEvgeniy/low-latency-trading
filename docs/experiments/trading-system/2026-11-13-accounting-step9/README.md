# Шаг 9: incremental accounting для reports

13 ноября 2026. По запросу пользователя inventory шаг закоммичен как `cae25838`,
затем Codex реализовал accounting delta для native/FIX report. New reservations,
LocalNotSent,reconcile/connection/halt сохраняют полный calculator. Matching иstrategy
не менялись. Это implementation Codex,не самостоятельная работа учащегося.

## Гипотеза и изменение

До правки каждый accepted/fill заново просматривал все orders,формировал exposures
иimmutable maps. Гипотеза:before/after одной заявки достаточно для обновления одной
cell итрёх scope totals без обхода истории. Критерий:correctness/reference/replay PASS,
одинаковый accepted state,ожидаемое снижение accounted order states иB/event во
всех3warmed A/Bпарах. Время оценивается отдельно,без обещания процента ускорения.

PreparedReport предоставляет owner/version-checked immutable before/after snapshots.
Risk готовит ReportAccounting plan:новые Exposure,OrderExposure,global/account/
instrument Scope иmetadata. Все arithmetic/allocation до publication. После успешной
подготовки под существующим risk monitor публикуются report+dedup+journal,обновляются
уже существующие accounting entries,затем accounting record. Между публикациями нет
callbacks/unlock. Map keys уже существуют иимеют controlled immutable types;
VM failures по прежнему исключены из domain failure atomicity contract.

Внутренние accounting maps теперь owner-held mutable LinkedHashMaps с immutable
values. Они не выдаются наружу. Public RiskSnapshot по прежнему создаёт detached
immutable map copies под monitor;positionExposure возвращает immutable record.
Старые snapshots/Exposure не меняются при следующих point publications.
Полный calculator формирует независимые maps до commit;rejected reservation или
failed reconciliation не мутируют активные containers.

Стоимость полного snapshot теперь оплачивается при чтении:frequent snapshot callers
могут получить дополнительное copying. W2inventory уже использует narrow getter;
улучшения performance всех workloads,включая W3,этим экспериментом не заявляются.

## Как считается delta

Для root берётся cached old OrderExposure,а new contribution вычисляется прежними
правилами liabilities,max actual/proposed Replace quantities/notionals иprice units.
Actual position меняется на signed cumQty delta. Из cell totals вычитаются старые
обязательства и добавляются новые. WorstLong/WorstShort пересчитываются checked
arithmetic;scope totals заменяют вклад одной cell. Gross scopes по прежнему не
net across accounts/instruments.

Все изменения только в prepared values до commit. OrderExposure после terminal
state остаётся в full snapshot с нулевой liability;исторические orders не удаляются.
Snapshot schema/checksums иmoney scale1/10000 сохранены.

## Long-boundary совместимость

Одной representable final position недостаточно:старый calculator проверяет signed
prefix sums в insertion order. Например,MAX+1 перед последующим hedge должен всё
ещё приводить к прежнему ArithmeticException,хотя final net position помещается.

Accounting хранит conservative maxCumQty bound. Если
`orderCount * maxCumQty <= Long.MAX_VALUE`,сумма абсолютных contributions любого
prefix не превышает MAX,поэтому prefix overflow невозможен. Условие проверяется
через деление без multiplication overflow. Bound пересчитывается полным calculator,
а после report обновляется max(oldBound,after.cumQty),поэтому не занижает максимум.
Уменьшение bound не требуется для correctness;консервативность может лишь включить
более дорогой fallback. На обычном W2qty1 условие выполняется.

Если bound небезопасен,используется прежний ordered full calculation по prepared
preview. Любой ArithmeticException вfast delta также проверяется через full path,
чтобы сохранить прежний ordered rejection/diagnostics. Fallback не публикует partial
state. Это не обход risk limits или замена checked арифметики saturating arithmetic.

Fast report accounting expected O(1),fallback O(history). Весь report/pipeline всё
ещё содержит другие growing-history scans/copies;вся система не объявляется O(1).

## Correctness

System build/preparePerformance/verifyIsolation/simulationDemo PASS:82test executions,
failures/errors/skipped0. R1–R4 exact replay/oracles PASS,все4прежних hashes.
[Final validation](validation-final.log),[test summary](validation-summary.json).

Три новых tests проверяют:

- 80orders по2accounts×2instruments,BUY/SELL,New/accept/partial/full fill:после каждого
  перехода независимый BigInteger full reconstruction positions,order exposures иscopes;
  retained full snapshot сохраняет старые maps/values;
- pending Replace maxima,Replace reject,fill race,successful Replace,partial reduction
  при pending Cancel иterminal fill —точные liability/position/global values;
- quantities околоLong.MAX_VALUE:representable final net3,но ordered prefix MAX+1;
  прежний exception,report не опубликован,старые orders/accounting/reservations сохранены,
  вjournal только штатный recovery Halt.

Existing tests также проверяют valid SELL acceptance сunrepresentable price,invalid/
duplicate/conflicting reports,prepared stale/foreign plans,failed reconciliation,
LocalNotSent иsnapshot immutability. После review добавлен arithmetic-error fallback,
затем весь system check/replay повторён (validation-final),до benchmarks.

## Exact diagnostic work counts

Две отдельные probe JVM,каждая5disposable+3late traces наfresh instances.
TransactionProbe считает успешные operations,не CPU instructions или unique objects.
Для delta entries=2(before/after states одного root);для full calculation entries=
число orders вscan. Runner независимо проверяет точные totals каждой trace.

| На2048measured events | До | После |
|---|---:|---:|
| calculate operations | 6144 | 6144 |
| Full/delta order states considered | 7 867 392 | 2 630 656 |
| tracker.copy calls | 2048 | 2048 |
| tracker copied entries | 10 481 664 | 10 481 664 |
| risk.commit calls/copied bindings | 6144/0 | 6144/0 |

After=2048full New calculations(2 622 464visits)+4096report deltas×2states.
Report full preview обход больше не выполняется на этой trace;fallback не нужен.
Нельзя трактовать heterogeneous state counts как число разных заявок илиbytes.
[Probe totals/windows](probe-summary.csv).

## Unprobed warmed A/B

Frozen baseline совпал поsource/class hashes сinventory-step8 after:
[verification](baseline-verification.txt). DIRECT/W2/CAPACITY/FIFO,10000/s,
2048measured+256localwarmup,seed2402,capacity1024,scalar telemetry,
HdrHistogram probes=true,windowEvents256,transaction timers=false,безJFR/C1/GC tuning.
Windows11,Corretto21.0.4+7-LTS,heap256–768MiB.

Три independent JVM пары A/B,B/A,A/B. Наfork5disposable+3late repeats,каждый с
новым business state. Каждая строка —median3late repeats,не три independent forks.

| Пара | До,µs/event | После,µs/event | Elapsed reduction | B/event reduction |
|---|---:|---:|---:|---:|
| 1 | 949,60 | 590,40 | 37,83% | 43,19% |
| 2 | 974,63 | 551,56 | 43,41% | 43,13% |
| 3 | 1011,01 | 556,17 | 44,99% | 43,04% |

Medians of fork medians:

| Метрика | До | После |
|---|---:|---:|
| Пачка2048,ms | 1996,03 | 1139,03 |
| Пачка/2048,µs/event | 974,63 | 556,17 |
| Owner B/event | 1 229 123 | 699 513 |

Критерий принят;elapsed также ниже во всех3парах. Выигрыш включает как report delta,
так иперенос immutable map materialization на public snapshot reads вместо каждого
calculator call. Это результат конкретного current protocol,не универсальный speedup.
Absolute times между сериями не baseline,проценты этапов не складываем. 5warmup traces
не доказывают steady state;mean здесь elapsed сdrain/source count,не mean fullCycle.
Risk target10000/s,<100µs сзапасом,<1ms scheduled p99 не достигнут.

8JVM(2probe+6timing)×8traces=64valid traces:correctnessPASS,2048sent/completed/fills,
outstanding/gatewayQueued/rejected/notSent/droppedExternal0. Проверены64authority
hashes и702frozen manifest entries,везде прежний checksum:
`19e3e9aeea65523f7125e154a01ca1c6c7a006c842764310cf77afc3a1500f2b`.
Tests/CPU analysis/другие benchmarks одновременно не запускались. Java preflight
не обнаружил activity,иной OS noise не исключён.

## Отдельный контрольный JFR

Post-change recording выполнен после A/B,теже5+3fresh-state traces,phase/owner filters.
В3late measured phases152CPU samples:

| Группа | Samples | Доля |
|---|---:|---:|
| tracker.copy | 49 | 32,2% |
| risk.calculate(full New) | 37 | 24,3% |
| matching.state.copy | 26 | 17,1% |
| strategy.ledger.copy | 16 | 10,5% |
| other | 24 | 15,8% |

Delta/report publish не выделились отдельными samples,что не означает нулевую
стоимость. Exact counters подтверждают4096delta operations. Major growing-history
work сместилась кNew reserve tracker copies/full accounting иmatching/strategy copies.
Samples —диагностические оценки,не точное method time или прогноз speedup.

JFR8traces тожеoraclePASS с темжеchecksum;8authority hashes и352manifest entries
проверены. Итого72valid traces. [Recording](jfr/raw/default-full-0/profile.jfr),
[focused analysis](jfr/raw/default-full-0/focused-analysis.json),[JFR verification](jfr/analysis.json).
Live analyzer получил категории новых delta/publish helpers;архивные analyses не менялись.

## Артефакты

[Summary64phases](summary.csv),[fork medians](forks.csv),[pairs/verification](comparison.json),
[raw](raw),[preflight](java-preflight.json),frozen inputs:[before](before),[after](after).
[Runner copy](runner.py),[analyzer copy](analyzer.py),live [tools](../accounting-step9).
JFR frozen inputs/settings/tools в[jfr](jfr). Capture variants после build через
snapshot-step2 runner,затем run(kind=probe/timing,variant=before/after,fork=N).
Existing variants/run directories не перезаписывать.

Следующий кандидат —reserveNew:он пока копирует tracker иполностью пересчитывает
accounting. Подготовка иpublication новой заявки без full copies —отдельный следующий
шаг;не реализован здесь. Matching/strategy histories также остаются growing.
