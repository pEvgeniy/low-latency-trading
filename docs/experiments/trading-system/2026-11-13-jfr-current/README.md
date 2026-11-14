# JFR текущего commit: конкретные CPU/allocation hot paths

13 ноября 2026. По запросу пользователя после commit prepared reports
`686b5103` сняты новые recordings. Business/runtime Java sources не менялись.
Frozen source/class hashes совпали с проверенной версией report-step7 after:
[verification](source-verification.txt). Повторная компиляция/tests не запускались:
использованы теже binaries,для которых уже прошли76tests иR1–R4 replay/oracles.

## Как снимали

Две отдельные fresh JVM с JFR full иодна fresh JVM без записи для контроля observer.
DIRECT/W2/CAPACITY/FIFO,rate10000,seed2402,2048measured+256localwarmup,
capacity1024,scalar telemetry,HdrHistogram probes=true,windowEvents256,
transactionDiagnostics=false. В каждой JVM5disposable traces+3late measured repeats,
каждая trace с новым business state. Corretto21.0.4+7-LTS,Windows11,heap256–768MiB.
Без C1-only или изменений GC flags.

JFR profile10ms execution sampling,allocation samples,compilation threshold0ms,
deoptimizations,GC,monitor-enter/park events;stackdepth128. Analyzer берёт **только
owner samples внутри трёх поздних org.hft.BenchmarkMeasurement intervals**.
Setup,256localwarmup,первые5disposable traces,oracle иfile output исключены.
Java CPU preflight не обнаружил activity;tests/анализ/другие benchmarks одновременно
с нагрузкой не запускались. Прочий host noise не исключён.

## Главная находка:accounting всё ещё пересобирается по всей истории

| Exclusive CPU sample group | JFR0:202samples | JFR1:213samples |
|---|---:|---:|
| risk.calculate(без preview) | 48,0% | 39,9% |
| accounting preview | 2,0% | 3,3% |
| tracker.copy | 13,9% | 16,9% |
| risk.snapshot | 12,4% | 14,6% |
| matching.state.copy | 6,9% | 8,9% |
| strategy.ledger.copy | 3,5% | 4,2% |
| Остальное | 13,4% | 12,2% |

Группы выбираются по innermost relevant frame,без двойного счёта. Inclusive
calculate+preview≈43–50% samples. CPU leaf лидер в обеих записях:
`java.util.ImmutableCollections$MapN.probe`(35samples каждая),далее HashMap
putVal/putMapEntries/resize. Это указывает на построение/работу maps,но само по
себе не доказывает pathological collisions или bug JVM.

Конкретные текущие строки PreTradeRiskManager:

- **460**:создание PositionKey/поиск accounting cell для каждой исторической заявки;
- **473**:`orderExposures.put(rootId,new OrderExposure(...))` для каждой заявки;
- **495**:`Map.copyOf(orderExposures)` при создании нового Accounting;
- **412**:повторный `decimal.movePointRight(4).longValueExact()` при расчёте notional.

В calculate остаются все сохранённые orders,включая завершённые. Существующая
корректная модель суммирует ихcumQty для позиции иформирует exposure map заново.
Ранее независимый exact probe проверил6144calculate calls и7 867 392order visits
на одну measured trace2048events. Здесь counts не выводятся из samples:
[проверка counts](../2026-11-13-report-step7/README.md).

## Где выделяется память

Доли **owner sampled allocation weight** в поздних measured phases:

| Группа | JFR0 | JFR1 |
|---|---:|---:|
| risk.calculate(без preview) | 52,3% | 54,1% |
| accounting preview | 1,3% | 1,2% |
| tracker.copy | 9,9% | 19,1% |
| risk.snapshot | 16,0% | 7,5% |
| matching.state.copy | 13,0% | 9,4% |
| strategy.ledger.copy | 2,2% | 4,2% |
| Остальное | 5,3% | 4,4% |

Самые заметные source allocation sites:строка473(OrderExposure+map entries),
строка460(PositionKey),строка412(BigDecimal conversion),строка495(immutable maps).
Risk calculation занимает больше половины sampled bytes в обеих записях.
Это оценки sampling,не точные bytes каждой строки. Отдельные доли между forks
заметно колеблются;не выводим exact acceleration из такого процента.

Whole measured exact ThreadMXBean counters≈2,737GB/trace,около1,337MB/source event.
Sampled weights за3late traces:7,737GB и8,184GB;точные owner bytes за теже3traces
≈8,212GB и8,211GB. Allocation sample weight может пересекать phase boundary своим
интервалом накопления;timestamp filtering не превращает sampling в точный accounting.

## Второй конкретный источник:inventory вызывает полный risk snapshot

Во **всех** owner CPU samples/allocated samples,содержащих risk.snapshot,его caller
в этих measured phases —`QuoteManager.inventory()`(25/31CPU samples).
Путь:onExecution→inventory→risk.snapshot→reservation states/map copies,
хотя inventory нужен один account/symbol exposure.

Строка348 заново строит states map по всем reservations;RiskSnapshot constructor
строка33 делает immutable reservation map. Прежние gateway flags уже переведены
на narrow reads;этот оставшийся caller относится к стратегии,не кgateway checks.
Поэтому проблема полного snapshot ещё не устранена повсеместно.

## Это CPU,GC или ожидание?

В поздних JFR phases owner CPU/wall≈92,8–98,6%,GC reported collection time32–36ms,
compiler aggregate1–31ms(обычно1–4ms). Recorded owner monitor-enter/park events0,
recorded owner deoptimization events0. Event thresholds могут скрывать короткие
ожидания;это не утверждение об отсутствии всех locks/GC pauses.
Основная наблюдаемая стоимость —работа CPU на copying/recalculation,а не длинные
блокировки. Точную причину прежней cold/warm divergence этот profile не устанавливает.

Median3late wall times по JVM:JFR0=1293,91ms,JFR1=1268,09ms,off-control=1345,04ms.
Один off fork не позволяет точно оценить observer effect. JFR data не принимается
за независимый throughput benchmark;absolute costs между сериями остаются переменными.
Current target<100µs/<1ms tails/устойчивые10000events/s не достигнут.

## Что делать по этим данным

1. Узкий ближайший кандидат:позиционный read API для QuoteManager.inventory вместо
   полного snapshot,с темже monitor иimmutable Exposure. Это адресует подтверждённый
   caller с12–15% CPU samples;такой же time gain заранее не обещается.
2. Основной структурный кандидат:обновлять accounting по before/after затронутой
   заявки,вместо6144полных пересчётов. Нужно сохранить checked arithmetic,scope totals,
   failure atomicity иfull snapshot contract. Удалять terminal orders без переноса
   исторической позиции нельзя.
3. Затем повторный profile:reserveNew по прежнему копирует tracker maps,но сейчас
   доминирует accounting. Matching/strategy histories —отдельные меньшие источники.

Business изменения в этом диагностическом шаге **не выполнялись**.

## Артефакты и проверка

3JVM×8traces=24valid traces. В каждойcorrectnessPASS,2048sent/completed/fills,
outstanding/gatewayQueued/rejected/notSent/droppedExternal0. Все24authority hashes
проверены,checksum прежний:
`19e3e9aeea65523f7125e154a01ca1c6c7a006c842764310cf77afc3a1500f2b`.
Проверены349frozen manifest entries.

- [JFR0](raw/default-full-0/profile.jfr),[JFR1](raw/default-full-1/profile.jfr).
- [Focused analysis0](raw/default-full-0/focused-analysis.json),[analysis1](raw/default-full-1/focused-analysis.json).
- [Combined analysis/verification](analysis.json),[24phase summary](summary.csv),[preflight](java-preflight.json).
- [Frozen binaries/source](instrumented),[JFC settings](diagnostic.jfc),[runner copy](runner-instrumented.py),[analyzer copy](analyzer.py).
- Raw exports,commands,exit codes,CPU properties иwindow metrics в[raw](raw).
  cpu.folded каждого recording содержит measured-owner stacks для flamegraph tools.

Live [runner](../jfr-current/run.py),[analyzer](../jfr-current/analyze.py).
Capture создаёт новые frozen inputs,run выполняет один bounded fork,analyze
фильтрует intervals/owner ипроверяет hashes. Не перезаписывать existing run directories.
