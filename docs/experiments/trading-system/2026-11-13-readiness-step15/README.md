# Шаг 15: O(1) readiness через точный unresolved count

Unpaced W2 A/B: **190,23 → 22,27 µs/event** по medians independent fork medians.
При подаче10k/s elapsed/count **198,66 → 99,98µs**, упираясь в pacing interval.
ScheduledFullCycle p99 median **197,13 → 1,31ms**, поэтому общий target<1ms и
длительная стабильность ещё не приняты. Correctness/113tests/checksums сохранены.

## Гипотеза и критерий

History profile подтвердил11reconciliationRequired scans и1validateCommand scan
за healthy W2 cycle. Счётчик per-order recovery flags должен убрать O(history)
работу из queries/command admission, сохраняя все прежние gate semantics.

Критерий: count равен независимому full scan после каждого lifecycle transition,
copy/replay и failed recovery не дают falsely ready state; прежние checksums,
duplicates/failed-event atomicity сохранены. В healthy cycle query/validate не
сканируют книгу, bulk recount не вызывается. Unpaced A/B должен показать снижение
времени во всех3парах. Allocation gain не является основной целью этого patch.

## Модель

unresolvedOrders = число OwnOrder.reconciliationRequired=true **включая terminal**.
Pending New/Cancel/Replace без recovery flag сам по себе счётчик не увеличивает.
Каждая single-order publication проходит putOrder: вычислить checked delta
newFlag−oldFlag до изменения map, затем map.put и count publication. В valid state
count0..orders.size, delta не создаёт дополнительного overflow case. Prepared
New/Report не меняют count до commit; discarded/stale/foreign/duplicates не влияют.

Оба существующих bulk orders.replaceAll (Disconnect/Halt) сохраняются; после них
count пересчитывается полным scan. Это rare recovery path, не обычный query.
withRecovery создаёт те же immutable snapshots; обычных callback/domain failures
в этой bulk replacement нет, VM failures по-прежнему вне контракта. Copy клонирует
maps и переносит точный count. Reconciliation/LocalNotSent/commands используют
тот же single-order publication helper. Полный journal/recovery policy не менялся.

reconciliationRequired = !connected || halted || count!=0. Command guard сохраняет
свой прежний predicate connected&&count0, outer halted guards прежние. Resume
требует halted&&connected&&count0. Никакой самостоятельной ready authorization
из count нет: kill switch, gateway state, mismatch, market freshness/readiness и
explicit reset остаются прежними. Reconnect/terminal fill не очищают recovery flag.

Tracker остаётся single-owner. Risk monitor сериализует его mutations/queries
как прежде, unlock/lock обеспечивает happens-before; отдельный atomic/volatile
readiness cache не добавлен. Public view/snapshots по-прежнему detached.
Queries/normal count updates O(1)/expectedO(1); bulk recovery/copies всё ещё O(history).

## Протокол

Frozen before/after classes/sources с SHA-256. Before равен afterledger-step14;
main diff только OrderLifecycleTracker.java, остальные patches одинаковые.

Основной A/B прежний: DIRECT/W2/CAPACITY, rate10000,count2048,warmup256,capacity1024,
seed2402,FIFO,scalar/windows256.3independent JVM pairs A/B,B/A,A/B,5disposable
prewarm+3late repeats/fork, fresh business state. Heap256m–768m, без agent/JFR/
transaction timers/JIT flag changes. Median3late/fork, затем median3fork medians.

Отдельно **unpaced rate0**: те же compiled variants/workload/config/repeats/pairs,
только без межсобытийного ожидания offered schedule. Его elapsed/count оценивает
capacity cost с harness/drain; не смешивается с paced average. Это важно, потому
что при rate10k elapsed/count включает pacing и ограничен примерно100µs/event.
Unpaced scheduledFullCycle не интерпретируется как реальная10k queue latency.

Отдельный corrected HistoryGrowth agent, N0..8192,3fresh fixtures/size/variant,
один cycle N→N+1, activebook2. Проверяются все14sizes/authority. Method wall counts
и observer overhead отделены от основного A/B; recount0 в healthy phase обязателен.
Существующие raw/frozen directories не перезаписывать; новый run — новый каталог.

## Correctness

`validation.log`: build/preparePerformance/simulationDemo/verifyIsolation PASS,
**113test executions**, failures/errors/skipped0; XML в tests/, totals в verification.json.
R1–R4 сохранили прежние exact replay/oracle SHA-256. Пять новых tests:

-180lifecycle chains: New, ACK, partial/full/raced Fill, Cancel pending/reduced,
  Replace/replaced/rejected, New rejection/LocalNotSent, Unknown Order rejects
  дляCancel/Replace, authority old/new version, duplicate/discarded preparation.
  После **каждого** transition count сравнивается с independent full scan view;
  проверяется прежний boolean predicate, периодически — copy и journal replay.
- Mixed active/PendingNew/filled/rejected/locally-unsent/terminal-with-pending states:
  Disconnect count3, reconnect не очищает, partial authority оставляет blocker,
  copy независим. Halt включает flagged terminals, исключает только прежний
  local-not-sent proof; count5. Count0 при halted всё ещё блокирует до Resume.
- Fill во время disconnect может сделать order terminal, но не очищает recovery;
  reconnect не разрешает New до authority. Следующий disconnect уже разрешённого
  terminal order сохраняет count0, но connected=false всё равно блокирует.
- Foreign/stale prepared report, duplicate и rejected authority не публикуют count.
  Нельзя замаскировать незавершённую заявку здоровым первым элементом или копией.
- Risk reconciliation очищает flags в candidate и достигает Resume, затем полный
  accounting получает fixed-point overflow на trusted improved SELL price.
  Live snapshot/orders/journal/count остаются прежними и не дают falsely ready;
  следующий valid authority успешно восстанавливает состояние.

Counter oracle читает сам private count, а не только boolean: halted/connection
иначе могли бы скрыть неверное значение. Reflection используется только для reads,
runtime maps/counters не подменяются. Все прежние risk/ledger/matching/gateway/
unknown-send/shared-budget и recovery tests сохранены. Все single-order writes
централизованы, bulk writes и copy отдельно проверены; mutable order state наружу нет.

## Unpaced capacity cost, rate0

| Пара | Before µs/event | After µs/event | Time reduction | Before B/event | After B/event |
|---|---:|---:|---:|---:|---:|
| 0 | 188,70 | 18,46 | 90,22% | 25238 | 25535 |
| 1 | 190,23 | 24,17 | 87,30% | 25158 | 27238 |
| 2 | 195,58 | 22,27 | 88,61% | 25566 | 26607 |
| Median fork medians | 190,23 | 22,27 | ≈88,29% | 25238 | 26607 |

Median batch2048 elapsed389,60 → 45,60ms. Это measured loop+metrics+drain/source
count, не чистая цена одного метода и не mean histogram. After fork medians18,46–24,17µs.
Finite-batch reciprocal≈44909events/s не называется sustained throughput.
Средняя стоимость в этом коротком capacity опыте ниже100µs с запасом; полная
acceptance требует более длинной серии/разных histories/достаточных tails.

Unpaced first/last window medians before45,64/328,83µs, after23,58/21,90µs.
Рост внутри этого короткого trace исчез; это не доказательство отсутствия любых
long-run costs. Unpaced fullCycle p99 median453,12 → 97,41µs. Unpaced scheduled
percentile не используется для10k target: due times этой capacity серии другие.

Owner allocations выросли в парах на1,18–8,27%, median≈25,2→26,6KB/event. Readiness
patch не является allocation optimization; источник небольшого unpaced сдвига
отдельно не установлен (JIT/conditioning/harness могут влиять). Это не скрыто
за сильным CPU gain и не приписывается самому primitive counter без доказательства.

## Scheduled10k/s

| Пара | Before elapsed/count, µs | After elapsed/count, µs | Before B/event | After B/event |
|---|---:|---:|---:|---:|
| 0 | 198,66 | 99,97 | 25096 | 36977 |
| 1 | 195,84 | 99,98 | 25270 | 46267 |
| 2 | 203,10 | 99,98 | 25318 | 27196 |
| Median fork medians | 198,66 | 99,98 | 25270 | 36977 |

After batch≈204,76ms соответствует offered trace2048events через100µs с первой
подачей приstart; это **включает ожидание**. Нельзя назвать100µs истинной средней
стоимостью обработки или сравнивать её напрямую с unpaced22µs как два speedups.

Medians девяти late windows/trace percentiles:

| Метрика | Before | After |
|---|---:|---:|
| Первое окно256, µs/event | 99,75 | 99,66 |
| Последнее окно256+drain, µs/event | 345,27 | 100,10 |
| fullCycle p99, µs | 448,51 | 157,95 |
| scheduledFullCycle p99, ms | 197,13 | 1,31 |

Это отдельные trace/window medians, не pooled histogram или medians fork medians
основной таблицы. Window costs включают boundary overhead, последний — drain.
На коротком trace прежнее накопление lag резко уменьшилось, но p99 goal<1ms
всё ещё не выполнен. Конечная duration/длительная память не приняты этим опытом.

## Откуда paced allocations

Scheduled owner bytes выросли до27–46KB/event по fork medians. После основных
серий выполнен отдельный **after JFR** на тех же business sources, с custom
measured-owner intervals,5disposable+3late traces. JFR/conditioning влияют на
timing/escape analysis; его bytes не смешиваются с основным A/B.

В late owner intervals sampled allocation weight106230256B из245948792B
(≈43,19%) относится к `BenchmarkRunner$$Lambda` из **BenchmarkRunner.run:192**:

```java
while (System.nanoTime() < due) { mode.poll(this::response); Thread.onSpinWait(); }
```

После ускорения business cycle owner чаще ждёт due time; в этой loop bound method
reference может материализоваться при каждом poll. Source site и sampled class
подтверждают **measurement-harness allocation hotspot**. Это не точная доля
нераспрофилированного A/B, не точные bytes/op и не доказательство, что вся разница
allocations вызвана только им. У object sampling есть phase-boundary uncertainty.
В CPU profile лишь9late samples — недостаточно для точных CPU долей остальных
компонентов. Прочие allocation sites в snapshot/L2/book тоже сохранены в export.

В этом patch polling loop не меняется, чтобы не смешивать readiness и harness
правки. Следующий отдельный measurement patch — cached response consumer, затем
повторная проверка paced tails/allocations и более длительный run. Если p99 улучшится,
это нужно измерить отдельно, а не объявлять заранее.

## History growth diagnostic

| N | Before11queries, ns | After11queries, ns | Before validate, ns | After validate, ns |
|---:|---:|---:|---:|---:|
| 0 | 700 | 300 | 1000 | 300 |
| 256 | 16700 | 300 | 3200 | 500 |
| 512 | 34000 | 100 | 6600 | 300 |
| 1024 | 101700 | 100 | 12500 | 400 |
| 2048 | 245900 | 200 | 27500 | 400 |
| 4096 | 226600 | 500 | 40400 | 600 |
| 8192 | 380500 | 300 | 73200 | 600 |

Exclusive wall method medians3fresh fixtures/size/variant сagent. Это nanosecond
timer measurements сobserver overhead/quantization/JVM noise, не точный CPU и
не доказательство zero cost. Число calls сохраняется11+1; их работа больше не
сканирует history. Bulk recount0 во всех healthy measured cycles. ПриN8192 owner
allocated cycle25824 → 24824B; memory hotspot здесь уже отсутствовал до patch.
42authority binaries совпали дляsameN before/after;14sizesN→N+1/activebook2 прежние.

## Верификация и воспроизведение

Scheduled48 +unpaced48 valid traces, в каждом2048sent/completed/fills,
0rejected/notSent/dropped/outstanding/queued-at-end. Обе серии имеют тот же checksum,
что прежний2048+256 W2, поскольку форма бизнес-событий не меняется с pacing.
96authority binaries и737frozen manifest entries проверены; window elapsed/
allocation sums точно равны whole phase. JFR добавляет8valid traces/binaries и
369manifest entries. Вместе с42history binaries проверено146authority files.
Общий W2 SHA-256:
`19e3e9aeea65523f7125e154a01ca1c6c7a006c842764310cf77afc3a1500f2b`.

Критерий correctness/no-false-ready/normal-no-scans/unpaced speedup выполнен.
Общая performance цель остаётся открытой. Hardware/JVM conditioning и heap state
не делают5prewarm steady state; независимого network producer здесь по-прежнему нет.
Tests/другие CPU benchmark нагрузки одновременно не запускались. Preflight Java CPU
check не исключает OS noise. Bulk recovery и rare invalid-data paths не ускорялись.

```powershell
.\gradlew.bat :trading-system:build :trading-system:preparePerformance :trading-system:simulationDemo
python docs/experiments/trading-system/snapshot-step2/run.py capture --output <NEW-RUN-DIR> --variant before
# Реализация/проверки after, затем capture --variant after.
# По3пары A/B,B/A,A/B для каждой series scheduled/unpaced, --fork0..2:
python docs/experiments/trading-system/readiness-step15/run.py --output <NEW-RUN-DIR> --kind timing --series scheduled --fork 0 --variant before
python docs/experiments/trading-system/readiness-step15/analyze.py <NEW-RUN-DIR> scheduled
python docs/experiments/trading-system/readiness-step15/analyze.py <NEW-RUN-DIR> unpaced
# Corrected HistoryGrowth agent в <NEW-RUN-DIR>/history-agent.jar:
python docs/experiments/trading-system/readiness-step15/history.py --output <NEW-RUN-DIR> --variant before
python docs/experiments/trading-system/readiness-step15/history.py --output <NEW-RUN-DIR> --variant after
python docs/experiments/trading-system/readiness-step15/history-analyze.py <NEW-RUN-DIR>
```

Raw/commands/frozen sources/classes/agent/snapshots/manifests не перезаписывать.
Only changed main file — OrderLifecycleTracker.java; performance sources одинаковы.
Exact JFR runner/analyzer/JFC/export commands сохранены в jfr/.

Данные: [scheduled](comparison.json), [unpaced](unpaced-comparison.json),
[all scheduled traces](summary.csv), [all unpaced traces](unpaced-summary.csv),
[history](history-comparison.csv), [JFR analysis](jfr/analysis.json),
[JFR recording](jfr/raw/default-full-0/profile.jfr).
